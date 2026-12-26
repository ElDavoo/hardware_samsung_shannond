// SPDX-License-Identifier: GPL-2.0-or-later
// usage: app_process / Epdg GATEWAY SECONDS [eaponly]  (as the user system)
// Brings up the tunnel for Wi-Fi calling (3GPP TS 24.302, SWu) with Android's
// own IKEv2 library and the SIM, prints its interface, addresses and P-CSCF,
// and keeps it for some seconds. Prints no identity of the subscriber.
import android.content.Context;
import android.net.*;
import android.net.ipsec.ike.*;
import android.net.eap.EapSessionConfig;
import android.net.ipsec.ike.exceptions.*;
import android.os.*;
import android.system.OsConstants;
import android.telephony.*;
import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.*;

public class Epdg {
    static Object tunnel;
    static IpSecManager ipsec;
    static Context context;
    static void say(String s) { System.out.println(s); }
    static Object call(Object o, String name, Object... args) throws Exception {
        for (Class<?> c = o.getClass(); c != null; c = c.getSuperclass())
            for (Method m : c.getDeclaredMethods())
                if (m.getName().equals(name) && m.getParameterCount() == args.length) {
                    m.setAccessible(true);
                    return m.invoke(o, args);
                }
        throw new NoSuchMethodException(name);
    }
    static String why(Throwable e) {
        StringBuilder s = new StringBuilder();
        for (; e != null; e = e.getCause()) s.append(e.getClass().getSimpleName()).append(": ").append(e.getMessage()).append(" | ");
        return s.toString().replaceAll("[0-9]{9,}", "<number>");
    }
    public static void main(String[] a) throws Exception {
        Looper.prepareMainLooper();
        Class.forName("android.telephony.TelephonyFrameworkInitializer").getMethod("setTelephonyServiceManager", Class.forName("android.os.TelephonyServiceManager"))
                .invoke(null, Class.forName("android.os.TelephonyServiceManager").getConstructor().newInstance());
        Class<?> at = Class.forName("android.app.ActivityThread");
        context = (Context) call(at.getMethod("systemMain").invoke(null), "getSystemContext");
        ipsec = context.getSystemService(IpSecManager.class);
        ConnectivityManager cm = context.getSystemService(ConnectivityManager.class);
        int sub = SubscriptionManager.getDefaultDataSubscriptionId();
        TelephonyManager tm = context.getSystemService(TelephonyManager.class).createForSubscriptionId(sub);
        String imsi = tm.getSubscriberId(), op = tm.getSimOperator();
        String mnc = op.substring(3), nai = "0" + imsi + "@nai.epc.mnc" + (mnc.length() == 2 ? "0" + mnc : mnc) + ".mcc" + op.substring(0, 3) + ".3gppnetwork.org";
        Network wifi = null;
        for (Network n : cm.getAllNetworks()) {
            NetworkCapabilities c = cm.getNetworkCapabilities(n);
            if (c != null && c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) wifi = n;
        }
        say("SIM " + op + ", Wi-Fi " + (wifi != null));
        boolean eapOnly = a.length > 2 && a[2].equals("eaponly");
        EapSessionConfig eap = new EapSessionConfig.Builder().setEapIdentity(nai.getBytes("US-ASCII"))
                .setEapAkaConfig(sub, TelephonyManager.APPTYPE_USIM).build();
        IkeSaProposal.Builder p = new IkeSaProposal.Builder()
                .addEncryptionAlgorithm(SaProposal.ENCRYPTION_ALGORITHM_AES_CBC, 128)
                .addEncryptionAlgorithm(SaProposal.ENCRYPTION_ALGORITHM_AES_CBC, 256)
                .addIntegrityAlgorithm(SaProposal.INTEGRITY_ALGORITHM_HMAC_SHA2_256_128)
                .addIntegrityAlgorithm(SaProposal.INTEGRITY_ALGORITHM_HMAC_SHA1_96)
                .addPseudorandomFunction(SaProposal.PSEUDORANDOM_FUNCTION_SHA2_256)
                .addPseudorandomFunction(SaProposal.PSEUDORANDOM_FUNCTION_HMAC_SHA1)
                .addDhGroup(SaProposal.DH_GROUP_2048_BIT_MODP).addDhGroup(SaProposal.DH_GROUP_1024_BIT_MODP);
        IkeSessionParams.Builder b = new IkeSessionParams.Builder()
                .setServerHostname(a[0]).setNetwork(wifi)
                .setLocalIdentification(new IkeRfc822AddrIdentification(nai))
                .setRemoteIdentification(new IkeFqdnIdentification("ims"))
                .setAuthEap(null, eap).addIkeSaProposal(p.build());
        call(b, "addPcscfServerRequest", OsConstants.AF_INET6);
        call(b, "addPcscfServerRequest", OsConstants.AF_INET);
        b.addIkeOption(IkeSessionParams.IKE_OPTION_ACCEPT_ANY_REMOTE_ID);
        if (eapOnly) b.addIkeOption(IkeSessionParams.IKE_OPTION_EAP_ONLY_AUTH);
        ChildSaProposal cp = new ChildSaProposal.Builder()
                .addEncryptionAlgorithm(SaProposal.ENCRYPTION_ALGORITHM_AES_CBC, 128)
                .addEncryptionAlgorithm(SaProposal.ENCRYPTION_ALGORITHM_AES_CBC, 256)
                .addIntegrityAlgorithm(SaProposal.INTEGRITY_ALGORITHM_HMAC_SHA2_256_128)
                .addIntegrityAlgorithm(SaProposal.INTEGRITY_ALGORITHM_HMAC_SHA1_96).build();
        TunnelModeChildSessionParams child = new TunnelModeChildSessionParams.Builder()
                .addInternalAddressRequest(OsConstants.AF_INET6).addInternalAddressRequest(OsConstants.AF_INET)
                .addChildSaProposal(cp).build();
        Executor ex = Executors.newSingleThreadExecutor();
        final Network net = wifi;
        IkeSession s = new IkeSession(context, b.build(), child, ex, new IkeSessionCallback() {
            public void onOpened(IkeSessionConfiguration c) {
                try {
                    say("IKE open, NAT/remote " + (c.getIkeSessionConnectionInfo() != null));
                    for (Object x : (List<?>) call(c, "getPcscfServers")) say("PCSCF " + ((java.net.InetAddress) x).getHostAddress());
                    tunnel = call(ipsec, "createIpSecTunnelInterface", c.getIkeSessionConnectionInfo().getLocalAddress(), c.getIkeSessionConnectionInfo().getRemoteAddress(), net);
                    say("IFACE " + call(tunnel, "getInterfaceName"));
                } catch (Throwable e) { say("open: " + why(e)); }
            }
            public void onClosed() { say("IKE closed"); }
            public void onClosedWithException(IkeException e) { say("IKE failed: " + e.getClass().getSimpleName() + " " + (e instanceof IkeProtocolException ? "error type " + ((IkeProtocolException) e).getErrorType() : "") + " " + why(e)); }
            public void onError(IkeException e) { say("IKE error: " + why(e)); }
        }, new ChildSessionCallback() {
            public void onOpened(ChildSessionConfiguration c) {
                try {
                    for (Object o : (List<?>) call(c, "getInternalAddresses")) { LinkAddress l = (LinkAddress) o; call(tunnel, "addAddress", l.getAddress(), l.getPrefixLength()); say("ADDR " + l); }
                    say("CHILD open");
                } catch (Throwable e) { say("child: " + why(e)); }
            }
            public void onClosed() { say("child closed"); }
            public void onClosedWithException(IkeException e) { say("child failed: " + why(e)); }
            public void onIpSecTransformCreated(IpSecTransform t, int direction) {
                try { call(ipsec, "applyTunnelModeTransform", tunnel, direction, t); say("transform " + direction); }
                catch (Throwable e) { say("transform: " + why(e)); }
            }
            public void onIpSecTransformDeleted(IpSecTransform t, int direction) { }
        });
        new Handler(Looper.getMainLooper()).postDelayed(() -> { s.close(); new Handler(Looper.getMainLooper()).postDelayed(() -> System.exit(0), 3000); }, Long.parseLong(a[1]) * 1000);
        Looper.loop();
    }
}
