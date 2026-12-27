# shannond

An open daemon for the Samsung Shannon modem of the Galaxy A3 2017 (SM-A320F,
Exynos7870), on the mainline kernel driver's WWAN ports. It replaces Samsung's
boot daemon and radio interface library; no Samsung userspace is used.

It also runs on the Galaxy Tab A 10.1 2016 LTE (SM-T585), which has the same
modem: libsamsung-ipc finds the device by its device tree compatible.

Layers:

- `core/`: no Android or front-end types. `Modem` (IPC and RFS channels,
  requests matched to their answers, notifications), `NvStore` + `RfsService`
  (the modem's non-volatile data, served from a file of our choice), and one
  module per domain: `Sim`, `Network`, `Data`, `Sms`, `Calls`. Single-threaded
  on an epoll `EventLoop`.
- `frontends/cli/`: `shannond` for Linux, one-line commands on a Unix socket.
- `frontends/aidl/`: the Android radio HAL (AIDL V5: config, modem, SIM,
  network, data, messaging, voice), `android.hardware.radio-service.a3y17lte`.
  The core runs on its own thread; binder calls are posted to its event loop.
  Each service derives from a generated base (`gen_stubs.py`, from the
  interfaces' frozen API) that answers REQUEST_NOT_SUPPORTED to everything it
  does not override. `Codec` (hex, base64, SIM file headers, AKA) has no
  Android dependencies and is tested on the host.
- `sim/`: a synthetic modem on SOCK_SEQPACKET socket pairs (which keep message
  boundaries like the WWAN ports) for the tests in `tests/`.

Message layouts come from libsamsung-ipc (`../libsamsung-ipc`, branch
a3y17lte), which carries the Shannon layouts worked out for this phone.

Build and test on the host (clang for its sanitizer runtime):

    CC=clang CXX=clang++ cmake -S . -B build -G Ninja -DSHANNOND_SANITIZE=ON
    ninja -C build && build/shannond_tests

The AIDL front end needs the Android tree to build, but its syntax can be
checked on the host against stand-ins for the NDK headers, generated from
the frozen radio API (`frontends/aidl/hostcheck`; nothing is linked):

    cmake -B build -DSHANNOND_AIDL_API=.../hardware/interfaces/radio/aidl/aidl_api
    ninja -C build aidl_check

In an Android tree (`Android.bp`): put this repository and libsamsung-ipc
(its `Android.bp` builds `libsamsung-ipc-shannon`) into the tree, then build
`android.hardware.radio-service.a3y17lte`. The device side (init, sepolicy,
firmware path, NV setup) is in the a3y17lte device tree.

Cross build for the phone's Alpine: `cmake/alpine-aarch64.cmake` with
`-DALPINE_SYSROOT=...` (the project's tools/modem/build-userspace does this).

Safety: nothing dials, sends an SMS or enters a PIN unless a front end asks
for it; the NV store is pointed at a working copy, not at the EFS partition.

The SIM's PIN: Android asks for it on the lock screen, with the attempts that
are left; PUK, changing the PIN and switching the question on and off work the
same way. Calls over LTE (IMS, `core/ims`), supplementary services, USSD, the
SIM toolkit and cell broadcast are in the code as well.

Networks can be searched and chosen by hand (Settings, or
`getAvailableNetworks` and `startNetworkScan`). The modem looks through all
its bands at once, which takes one to two minutes without data, and names
networks and their technology, not cells: a scan result has no cell identity
and no signal. The modem reports 3 for a choice by hand and 6 once it moved
from 3G to LTE in the chosen network; both are "manual".

## IMS: calls over LTE and Wi-Fi

It is meant for every operator, so there is nothing to add for a new one:

- The identities and the home domain come from the SIM (ISIM, or the IMSI by
  TS 23.003), the P-CSCF from the network.
- All values are GSMA IR.92's. Only an operator that needs others gets a
  profile (`core/ims/profile.cc`; so far O2 CZ, from its own firmware).
- The PDN is asked for with IPv4 and IPv6 together, then IPv6, then IPv4.
- IPsec is offered with AES and without encryption. If the network does not
  offer any IPsec (no `Security-Server`, or 420 for `sec-agree`), the
  registration goes on without; a profile can forbid that.

**Tried with real SIMs, registration only:**

| Network | Over LTE | Over Wi-Fi |
| --- | --- | --- |
| WindTre / Very Mobile IT (222-88) | registers (SM-T585) | registers (SM-T585) |

O2 CZ (230-02) is the network this code was written for (A3 2017). For all
others there are only the tests against a simulated P-CSCF with the variants
above. Reports are welcome.

IMS stays off until a front end switches it on (`IShannonIms.setEnabled`, or
`ims on` on the command line).

WindTre's P-CSCF, for example, answers 494 to any request over the security associations
that lacks `Security-Verify` and `Require`/`Proxy-Require: sec-agree`
(RFC 3329), so every request carries them.

Wi-Fi calling needs a tunnel to the operator's gateway (ePDG). `tools/epdg`
is a test program that builds it with Android's own IKEv2 library and the SIM;
`run.sh auto SECONDS` finds the gateway: names that operators have of their
own (`gateways.txt`, facts from the CC0 data of
[open-carrier-data](https://github.com/open-carrier-data/open-carrier-data)),
then the standard one, `epdg.epc.mncMNC.mccMCC.pub.3gppnetwork.org`
(127.0.0.1 as answer means that there is none), each with the SIM alone
(EAP-AKA only) and with a certificate. Try it with your own operator's gateway
only: the login carries the subscriber's number.
`ims wlan IFACE PCSCF,PCSCF` then registers through its interface. WindTre's
gateway wants IKEv2 with EAP-AKA only (it proves itself through the SIM, not
with a certificate: `IKE_OPTION_EAP_ONLY_AUTH`) and calls itself by another name than the access
point (`IKE_OPTION_ACCEPT_ANY_REMOTE_ID`). It gives an IPv4 address and two
P-CSCFs. Only the registration is done over Wi-Fi, no calls: the modem's
voice engine takes its sound packets from LTE only.

Open on the SM-T585: the modem never answers `IPC_IMS_ENGINE` (0x1609, mode 0
or 0xd2, before or after the registration; mode 1 gets 0x8001). Without the
voice engine a call over LTE has no sound, so leave IMS off there: once
registered, incoming calls arrive over LTE.

Not done: text telephones (TTY), PIN2 and fixed dialling, unlocking a network lock.
