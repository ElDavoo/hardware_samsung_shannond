// SPDX-License-Identifier: GPL-2.0-or-later
// usage: app_process / Epdg GATEWAY|auto SECONDS [TABLE]  (as the user system)
// auto: finds the gateway of the SIM's operator, with names from TABLE (gateways.txt)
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
    // The names to try for a SIM: the operator's own if the table has one, then that of TS 23.003, 19.4.2.9.2
    static List<String> gateways(String op, String table) {
        List<String> l = new ArrayList<>();
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(table))) {
            for (String s; (s = r.readLine()) != null; ) {
                String[] w = s.split(" ");
                if (!s.startsWith("#") && Arrays.asList(w).subList(1, w.length).contains(op)) l.add(w[0]);
            }
        } catch (java.io.IOException e) { }
        String mnc = op.substring(3);
        l.add("epdg.epc.mnc" + (mnc.length() == 2 ? "0" + mnc : mnc) + ".mcc" + op.substring(0, 3) + ".pub.3gppnetwork.org");
        return l;
    }
    interface Way { void run() throws Exception; }
    static final Deque<Way> ways = new ArrayDeque<>();
    static volatile IkeSession session;
    static volatile boolean up;
    static void next() {
        Way w = ways.poll();
        if (w == null) { say("FAILED: no way left"); System.exit(1); }
        try { w.run(); } catch (Exception e) { say("not possible: " + why(e)); next(); }
    }
    static void again(IkeException e) { if (!up) new Handler(Looper.getMainLooper()).post(Epdg::next); }
    static void open(String gateway, boolean eapOnly, int sub, String nai, Network wifi) throws Exception {
        say("trying " + gateway + (eapOnly ? ", SIM only" : ", with certificate"));
        EapSessionConfig eap = new EapSessionConfig.Builder().setEapIdentity(nai.getBytes("US-ASCII"))
                .setEapAkaConfig(sub, TelephonyManager.APPTYPE_USIM).build();
        IkeSaProposal.Builder p = new IkeSaProposal.Builder()
                .addEncryptionAlgorithm(SaProposal.ENCRYPTION_ALGORITHM_AES_CBC, 128)
                .addEncryptionAlgorithm(SaProposal.ENCRYPTION_ALGORITHM_AES_CBC, 256)
                .addIntegrityAlgorithm(SaProposal.INTEGRITY_ALGORITHM_HMAC_SHA2_256_128)
                .addIntegrityAlgorithm(SaProposal.INTEGRITY_ALGORITHM_HMAC_SHA1_96)
                .addPseudorandomFunction(SaProposal.PSEUDORANDOM_FUNCTION_SHA2_256)
                .addPseudorandomFunction(SaProposal.PSEUDORANDOM_FUNCTION_HMAC_SHA1)
                .addDhGroup(SaProposal.DH_GROUP_2048_BIT_MODP).addDhGroup(SaProposal.DH_GROUP_1024_BIT_MODP)
                .addDhGroup(SaProposal.DH_GROUP_3072_BIT_MODP).addDhGroup(SaProposal.DH_GROUP_4096_BIT_MODP);
        IkeSaProposal gcm = new IkeSaProposal.Builder()
                .addEncryptionAlgorithm(SaProposal.ENCRYPTION_ALGORITHM_AES_GCM_16, 128)
                .addEncryptionAlgorithm(SaProposal.ENCRYPTION_ALGORITHM_AES_GCM_16, 256)
                .addPseudorandomFunction(SaProposal.PSEUDORANDOM_FUNCTION_SHA2_256)
                .addPseudorandomFunction(SaProposal.PSEUDORANDOM_FUNCTION_HMAC_SHA1)
                .addDhGroup(SaProposal.DH_GROUP_2048_BIT_MODP).addDhGroup(SaProposal.DH_GROUP_3072_BIT_MODP)
                .addDhGroup(SaProposal.DH_GROUP_4096_BIT_MODP).build();
        IkeSessionParams.Builder b = new IkeSessionParams.Builder()
                .setServerHostname(gateway).setNetwork(wifi)
                .setLocalIdentification(new IkeRfc822AddrIdentification(nai))
                .setRemoteIdentification(new IkeFqdnIdentification("ims"))
                .setAuthEap(null, eap).addIkeSaProposal(p.build()).addIkeSaProposal(gcm);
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
                .addChildSaProposal(cp).addChildSaProposal(new ChildSaProposal.Builder()
                        .addEncryptionAlgorithm(SaProposal.ENCRYPTION_ALGORITHM_AES_GCM_16, 128)
                        .addEncryptionAlgorithm(SaProposal.ENCRYPTION_ALGORITHM_AES_GCM_16, 256).build()).build();
        Executor ex = Executors.newSingleThreadExecutor();
        final Network net = wifi;
        session = new IkeSession(context, b.build(), child, ex, new IkeSessionCallback() {
            public void onOpened(IkeSessionConfiguration c) {
                try {
                    say("IKE open, NAT/remote " + (c.getIkeSessionConnectionInfo() != null));
                    for (Object x : (List<?>) call(c, "getPcscfServers")) say("PCSCF " + ((java.net.InetAddress) x).getHostAddress());
                    tunnel = call(ipsec, "createIpSecTunnelInterface", c.getIkeSessionConnectionInfo().getLocalAddress(), c.getIkeSessionConnectionInfo().getRemoteAddress(), net);
                    say("IFACE " + call(tunnel, "getInterfaceName"));
                } catch (Throwable e) { say("open: " + why(e)); }
            }
            public void onClosed() { say("IKE closed"); }
            public void onClosedWithException(IkeException e) { say("IKE failed: " + e.getClass().getSimpleName() + " " + (e instanceof IkeProtocolException ? "error type " + ((IkeProtocolException) e).getErrorType() : "") + " " + why(e)); again(e); }
            public void onError(IkeException e) { say("IKE error: " + why(e)); }
        }, new ChildSessionCallback() {
            public void onOpened(ChildSessionConfiguration c) {
                try {
                    for (Object o : (List<?>) call(c, "getInternalAddresses")) { LinkAddress l = (LinkAddress) o; call(tunnel, "addAddress", l.getAddress(), l.getPrefixLength()); say("ADDR " + l); }
                    up = true; say("CHILD open");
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
        final Network[] wifi0 = {wifi};
        say("SIM " + op + ", Wi-Fi " + (wifi != null));
        int seconds = Integer.parseInt(a[1]);
        for (String g : a[0].equals("auto") ? gateways(op, a.length > 2 ? a[2] : "") : List.of(a[0])) {
            boolean found = false;
            try {
                for (java.net.InetAddress x : wifi.getAllByName(g)) found |= !x.isLoopbackAddress();
            } catch (java.net.UnknownHostException e) { say(why(e)); }
            say("GATEWAY " + g + (found ? "" : ": no such name"));
            // Most gateways prove themselves through the SIM only, others with a certificate as well
            if (found) for (boolean eapOnly : new boolean[] {true, false}) ways.add(() -> open(g, eapOnly, sub, nai, wifi0[0]));
        }
        next();
        new Handler(Looper.getMainLooper()).postDelayed(() -> { if (session != null) session.close(); new Handler(Looper.getMainLooper()).postDelayed(() -> System.exit(0), 3000); }, seconds * 1000L);
        Looper.loop();
    }
}
