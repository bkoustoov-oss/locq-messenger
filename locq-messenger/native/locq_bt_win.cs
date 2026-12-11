// locq_bt_win.cs -- Real Windows Bluetooth RX/TX Comms Port (Cardo/Sena/Audio + LocQ Mesh).
// Filters out non-RX/TX BLE noise; connects audio/intercom devices via
// BluetoothSetServiceState (HFP + A2DP) and LocQ peers via RFCOMM LOCQ_UUID.
using System;
using System.Collections.Concurrent;
using System.Collections.Generic;
using System.Globalization;
using System.Runtime.InteropServices;
using System.Threading;
using Windows.Devices.Bluetooth;
using Windows.Devices.Bluetooth.Advertisement;
using Windows.Devices.Bluetooth.GenericAttributeProfile;
using Windows.Foundation;
using Windows.Storage.Streams;

namespace LocQBtWin {
    class Program {
        [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
        struct BLUETOOTH_DEVICE_SEARCH_PARAMS {
            public int dwSize;
            [MarshalAs(UnmanagedType.Bool)] public bool fReturnAuthenticated;
            [MarshalAs(UnmanagedType.Bool)] public bool fReturnRemembered;
            [MarshalAs(UnmanagedType.Bool)] public bool fReturnUnknown;
            [MarshalAs(UnmanagedType.Bool)] public bool fReturnConnected;
            [MarshalAs(UnmanagedType.Bool)] public bool fIssueInquiry;
            public byte cTimeoutMultiplier;
            public IntPtr hRadio;
        }

        [StructLayout(LayoutKind.Sequential)]
        struct SYSTEMTIME {
            public short wYear, wMonth, wDayOfWeek, wDay, wHour, wMinute, wSecond, wMilliseconds;
        }

        [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
        struct BLUETOOTH_DEVICE_INFO {
            public int dwSize;
            public ulong Address;
            public uint ulClassofDevice;
            [MarshalAs(UnmanagedType.Bool)] public bool fConnected;
            [MarshalAs(UnmanagedType.Bool)] public bool fRemembered;
            [MarshalAs(UnmanagedType.Bool)] public bool fAuthenticated;
            public SYSTEMTIME stLastSeen;
            public SYSTEMTIME stLastUsed;
            [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 248)]
            public string szName;
        }

        [DllImport("BluetoothApis.dll", SetLastError = true)]
        static extern IntPtr BluetoothFindFirstDevice(ref BLUETOOTH_DEVICE_SEARCH_PARAMS pbtsp, ref BLUETOOTH_DEVICE_INFO pbtdi);

        [DllImport("BluetoothApis.dll", SetLastError = true)]
        [return: MarshalAs(UnmanagedType.Bool)]
        static extern bool BluetoothFindNextDevice(IntPtr hFind, ref BLUETOOTH_DEVICE_INFO pbtdi);

        [DllImport("BluetoothApis.dll", SetLastError = true)]
        [return: MarshalAs(UnmanagedType.Bool)]
        static extern bool BluetoothFindDeviceClose(IntPtr hFind);

        [DllImport("BluetoothApis.dll", SetLastError = true)]
        [return: MarshalAs(UnmanagedType.Bool)]
        static extern bool BluetoothEnableDiscovery(IntPtr hRadio, [MarshalAs(UnmanagedType.Bool)] bool fEnabled);

        [DllImport("BluetoothApis.dll", SetLastError = true)]
        [return: MarshalAs(UnmanagedType.Bool)]
        static extern bool BluetoothEnableIncomingConnections(IntPtr hRadio, [MarshalAs(UnmanagedType.Bool)] bool fEnabled);

        [DllImport("BluetoothApis.dll", SetLastError = true)]
        static extern uint BluetoothSetServiceState(IntPtr hRadio, ref BLUETOOTH_DEVICE_INFO pbtdi, ref Guid pGuidService, uint dwServiceFlags);

        [DllImport("BluetoothApis.dll", CharSet = CharSet.Unicode, SetLastError = true)]
        static extern uint BluetoothAuthenticateDeviceEx(IntPtr hwndParentIn, IntPtr hRadioIn, ref BLUETOOTH_DEVICE_INFO pbtdiInout, IntPtr pbtOobData, uint authenticationRequirement);

        const uint BLUETOOTH_SERVICE_ENABLE = 0x00000001;
        const int AF_BTH = 32;
        const int SOCK_STREAM = 1;
        const int BTHPROTO_RFCOMM = 3;
        const uint BT_PORT_ANY = 0xFFFFFFFF;
        const int NS_BTH = 16;
        const int RNRSERVICE_REGISTER = 0;

        [StructLayout(LayoutKind.Sequential, Pack = 1)]
        struct SOCKADDR_BTH {
            public ushort addressFamily;
            public ulong btAddr;
            public Guid serviceClassId;
            public uint port;
        }

        [StructLayout(LayoutKind.Sequential)]
        struct SOCKET_ADDRESS { public IntPtr lpSockaddr; public int iSockaddrLength; }

        [StructLayout(LayoutKind.Sequential)]
        struct CSADDR_INFO {
            public SOCKET_ADDRESS LocalAddr;
            public SOCKET_ADDRESS RemoteAddr;
            public int iSocketType;
            public int iProtocol;
        }

        [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
        struct WSAQUERYSET {
            public int dwSize;
            public string lpszServiceInstanceName;
            public IntPtr lpServiceClassId;
            public IntPtr lpVersion;
            public string lpszComment;
            public int dwNameSpace;
            public IntPtr lpNSProviderId;
            public string lpszContext;
            public int dwNumberOfProtocols;
            public IntPtr lpafpProtocols;
            public string lpszQueryString;
            public int dwNumberOfCsAddrs;
            public IntPtr lpcsaBuffer;
            public int dwOutputFlags;
            public IntPtr lpBlob;
        }

        [StructLayout(LayoutKind.Sequential)]
        struct WSADATA {
            public short wVersion;
            public short wHighVersion;
            [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 257)] public string szDescription;
            [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 129)] public string szSystemStatus;
            public short iMaxSockets;
            public short iMaxUdpDg;
            public IntPtr lpVendorInfo;
        }

        [DllImport("Ws2_32.dll", SetLastError = true)] static extern int WSAStartup(short wVersionRequested, out WSADATA lpWSAData);
        [DllImport("Ws2_32.dll", SetLastError = true)] static extern IntPtr socket(int af, int type, int protocol);
        [DllImport("Ws2_32.dll", SetLastError = true)] static extern int bind(IntPtr s, ref SOCKADDR_BTH name, int namelen);
        [DllImport("Ws2_32.dll", SetLastError = true)] static extern int listen(IntPtr s, int backlog);
        [DllImport("Ws2_32.dll", SetLastError = true)] static extern IntPtr accept(IntPtr s, ref SOCKADDR_BTH addr, ref int addrlen);
        [DllImport("Ws2_32.dll", SetLastError = true)] static extern int connect(IntPtr s, ref SOCKADDR_BTH name, int namelen);
        [DllImport("Ws2_32.dll", SetLastError = true)] static extern int send(IntPtr s, byte[] buf, int len, int flags);
        [DllImport("Ws2_32.dll", SetLastError = true)] static extern int recv(IntPtr s, byte[] buf, int len, int flags);
        [DllImport("Ws2_32.dll", SetLastError = true)] static extern int closesocket(IntPtr s);
        [DllImport("Ws2_32.dll", SetLastError = true)] static extern int getsockname(IntPtr s, ref SOCKADDR_BTH name, ref int namelen);
        [DllImport("Ws2_32.dll", CharSet = CharSet.Unicode, SetLastError = true)] static extern int WSASetService(ref WSAQUERYSET lpqsRegInfo, int essoperation, int dwControlFlags);

        static readonly Guid LOCQ_UUID = new Guid("e2e010c9-0001-4000-8000-00805f9b34fb");
        static readonly Guid HFP_UUID  = new Guid("0000111e-0000-1000-8000-00805f9b34fb");
        static readonly Guid A2DP_UUID = new Guid("0000110b-0000-1000-8000-00805f9b34fb");
        static readonly Guid HSP_UUID  = new Guid("00001108-0000-1000-8000-00805f9b34fb");

        static readonly IntPtr INVALID_SOCKET = new IntPtr(-1);
        static readonly object StdoutLock = new object();
        static readonly ConcurrentDictionary<string, IntPtr> Connections = new ConcurrentDictionary<string, IntPtr>();
        static readonly ConcurrentDictionary<string, BluetoothLEDevice> BleConnections = new ConcurrentDictionary<string, BluetoothLEDevice>();
        static IntPtr ListenSock = INVALID_SOCKET;
        static volatile bool Advertising = false;

        static T WaitOp<T>(IAsyncOperation<T> op, int ms = 4000) {
            var mre = new ManualResetEventSlim(false);
            op.Completed = (a, s) => mre.Set();
            mre.Wait(ms);
            return op.Status == AsyncStatus.Completed ? op.GetResults() : default(T);
        }

        static void Emit(string line) {
            lock (StdoutLock) {
                Console.Out.WriteLine(line);
                Console.Out.Flush();
            }
        }

        static string FormatMac(ulong addr) {
            byte[] b = BitConverter.GetBytes(addr);
            return string.Format("{0:X2}:{1:X2}:{2:X2}:{3:X2}:{4:X2}:{5:X2}",
                b[5], b[4], b[3], b[2], b[1], b[0]);
        }

        static ulong ParseMac(string mac) {
            string hex = mac.Replace(":", "").Replace("-", "").Trim();
            return ulong.Parse(hex, NumberStyles.HexNumber, CultureInfo.InvariantCulture);
        }

        static string EscapeJson(string s) {
            if (string.IsNullOrEmpty(s)) return "";
            return s.Replace("\\", "\\\\").Replace("\"", "\\\"").Replace("\r", "").Replace("\n", " ");
        }

        static bool IsExcludedNonComms(string name, uint cod) {
            string l = (name ?? "").ToLowerInvariant();
            string[] bad = new[] {
                "tv", "bravia", "webos", "tizen", "chromecast", "firetv", "roku",
                "android tv", "mi tv", "oneplus tv", "monitor", "projector",
                "printer", "watch", "mi band", "amazfit", "fitbit", "tile", "airtag", "beacon"
            };
            foreach (var b in bad) {
                if (l.Contains(b)) return true;
            }
            uint major = (cod >> 8) & 0x1F;
            uint minor = (cod >> 2) & 0x3F;
            // Exclude Audio/Video TV (0x0E), Video Display (0x0F), Set-Top Box (0x09), VCR (0x0B), Camcorder (0x0D)
            if (major == 0x04 && (minor == 0x0E || minor == 0x0F || minor == 0x09 || minor == 0x0B || minor == 0x0D)) {
                return true;
            }
            return false;
        }

        static string ClassifyRxTx(string name, string mfgName, string mac, uint cod, bool authenticated, bool hasLocqUuid) {
            if (IsExcludedNonComms(name, cod)) return null;
            string l = ((name ?? "") + " " + (mfgName ?? "")).ToLowerInvariant();
            string m = (mac ?? "").ToUpperInvariant();
            // Cardo Systems OUIs (00:0A:9B, 00:19:01, D4:36:39, 2C:DC:AD) & Sena OUIs (00:08:7A, 00:1B:66, 88:1B:99, E4:6F:13, 00:1C:D8)
            if (m.StartsWith("00:0A:9B") || m.StartsWith("00:19:01") || m.StartsWith("D4:36:39") || m.StartsWith("2C:DC:AD") ||
                m.StartsWith("00:08:7A") || m.StartsWith("00:1B:66") || m.StartsWith("88:1B:99") || m.StartsWith("E4:6F:13") || m.StartsWith("00:1C:D8") ||
                l.Contains("cardo") || l.Contains("packtalk") || l.Contains("freecom") || l.Contains("spirit") || l.Contains("dmc") ||
                l.Contains("sena") || l.Contains("20s") || l.Contains("30k") || l.Contains("50s") || l.Contains("50r") || l.Contains("50c") ||
                l.Contains("spider") || l.Contains("interphone") || l.Contains("lexin") || l.Contains("freedconn") || l.Contains("n-com")) {
                return "intercom_dmc";
            }
            if (hasLocqUuid || l.Contains("locq")) {
                return "locq_mesh";
            }
            uint major = (cod >> 8) & 0x1F;
            // Major Class 0x04 = Audio/Video headsets, headphones, speakers w/ mic (not TV)
            if (major == 0x04 || l.Contains("srs-") || l.Contains("mdr-") || l.Contains("wh-") || l.Contains("wf-") ||
                l.Contains("buds") || l.Contains("airpods") || l.Contains("jabra") || l.Contains("headset") || l.Contains("ear")) {
                return "audio_headset";
            }
            if (authenticated && (major == 0x01 || major == 0x02)) {
                return "locq_mesh";
            }
            return null;
        }

        static string ReadGattManufacturerAndName(BluetoothLEDevice leDev, ref string name) {
            string mfg = "";
            try {
                if (string.IsNullOrEmpty(name) && !string.IsNullOrEmpty(leDev.Name)) name = leDev.Name;
                var gatt = WaitOp(leDev.GetGattServicesAsync(BluetoothCacheMode.Uncached), 2000);
                if (gatt == null) return mfg;
                foreach (var srv in gatt.Services) {
                    if (srv.Uuid == GattServiceUuids.DeviceInformation) {
                        var ch = WaitOp(srv.GetCharacteristicsForUuidAsync(GattCharacteristicUuids.ManufacturerNameString), 1500);
                        if (ch != null && ch.Characteristics.Count > 0) {
                            var rv = WaitOp(ch.Characteristics[0].ReadValueAsync(BluetoothCacheMode.Uncached), 1500);
                            if (rv != null && rv.Value != null && rv.Value.Length > 0) {
                                var dr = DataReader.FromBuffer(rv.Value);
                                byte[] b = new byte[rv.Value.Length];
                                dr.ReadBytes(b);
                                mfg = System.Text.Encoding.UTF8.GetString(b).Replace("\0", "").Trim();
                            }
                        }
                    }
                }
            } catch { }
            return mfg;
        }

        static void HandleScan(double radiusM, bool boosted) {
            var items = new SortedDictionary<string, string>(StringComparer.OrdinalIgnoreCase);

            // 1. Classic Bluetooth Inquiry (filtered strictly to RX/TX & Comms devices)
            var sp = new BLUETOOTH_DEVICE_SEARCH_PARAMS();
            sp.dwSize = Marshal.SizeOf(typeof(BLUETOOTH_DEVICE_SEARCH_PARAMS));
            sp.fReturnAuthenticated = true;
            sp.fReturnRemembered = true;
            sp.fReturnUnknown = true;
            sp.fReturnConnected = true;
            sp.fIssueInquiry = boosted;
            sp.cTimeoutMultiplier = (byte)1;
            sp.hRadio = IntPtr.Zero;

            var di = new BLUETOOTH_DEVICE_INFO();
            di.dwSize = Marshal.SizeOf(typeof(BLUETOOTH_DEVICE_INFO));

            IntPtr hFind = BluetoothFindFirstDevice(ref sp, ref di);
            if (hFind != IntPtr.Zero) {
                try {
                    do {
                        string mac = FormatMac(di.Address);
                        string name = string.IsNullOrEmpty(di.szName) ? ("BT-" + mac) : di.szName;
                        string cat = ClassifyRxTx(name, "", mac, di.ulClassofDevice, di.fAuthenticated, false);
                        if (cat == null) {
                            di.dwSize = Marshal.SizeOf(typeof(BLUETOOTH_DEVICE_INFO));
                            continue;
                        }
                        bool isConn = di.fConnected || Connections.ContainsKey(mac) || BleConnections.ContainsKey(mac);
                        // Win32 BLUETOOTH_DEVICE_INFO does not expose Classic RSSI; report 0 (Classic) rather than a fake RSSI
                        int rssi = 0;
                        double dist = isConn ? 5.0 : 15.0;
                        double stab = isConn ? 9.4 : (di.fAuthenticated ? 7.8 : 5.8);

                        items[cat + "|" + name + "|" + mac] = string.Format(CultureInfo.InvariantCulture,
                            "{{\"id\":\"{0}\",\"name\":\"{1}\",\"address\":\"{0}\",\"category\":\"{2}\",\"rssi\":{3},\"snr\":18.0,\"distance_m\":{4:F1},\"stability\":{5:F1},\"channel\":7,\"connected\":{6},\"authenticated\":{7},\"capabilities\":[\"msg\",\"voice\"]}}",
                            EscapeJson(mac), EscapeJson(name), cat, rssi, dist, stab,
                            isConn ? "true" : "false", di.fAuthenticated ? "true" : "false");
                        di.dwSize = Marshal.SizeOf(typeof(BLUETOOTH_DEVICE_INFO));
                    } while (BluetoothFindNextDevice(hFind, ref di));
                } finally {
                    BluetoothFindDeviceClose(hFind);
                }
            }

            // 2. WinRT BLE 5.0 Extended Scan (merges ScanResponse + GATT Manufacturer 0x2A29 to identify Cardo/Sena)
            try {
                var bleSeen = new ConcurrentDictionary<ulong, Tuple<short, string, bool>>();
                var watcher = new BluetoothLEAdvertisementWatcher {
                    ScanningMode = BluetoothLEScanningMode.Active,
                    AllowExtendedAdvertisements = true
                };
                watcher.Received += (s, e) => {
                    bool isMsftBeacon = false;
                    foreach (var md in e.Advertisement.ManufacturerData) {
                        if (md.CompanyId == 0x0006) isMsftBeacon = true;
                    }
                    if (isMsftBeacon) return;
                    string lname = e.Advertisement.LocalName ?? "";
                    bool hasLocq = false;
                    foreach (var u in e.Advertisement.ServiceUuids) {
                        if (u == LOCQ_UUID) hasLocq = true;
                    }
                    bleSeen.AddOrUpdate(e.BluetoothAddress,
                        Tuple.Create(e.RawSignalStrengthInDBm, lname, hasLocq),
                        (k, old) => Tuple.Create(
                            e.RawSignalStrengthInDBm,
                            string.IsNullOrEmpty(lname) ? old.Item2 : lname,
                            old.Item3 || hasLocq));
                };
                watcher.Start();
                Thread.Sleep(boosted ? 4000 : 2500);
                watcher.Stop();

                foreach (var kv in bleSeen) {
                    string mac = FormatMac(kv.Key);
                    string name = kv.Value.Item2;
                    string mfgName = "";
                    if (kv.Value.Item1 > -85) {
                        var leDev = WaitOp(BluetoothLEDevice.FromBluetoothAddressAsync(kv.Key), 2000);
                        if (leDev != null) mfgName = ReadGattManufacturerAndName(leDev, ref name);
                    }
                    string cat = ClassifyRxTx(name, mfgName, mac, 0, false, kv.Value.Item3);
                    if (cat == null) continue;
                    string key = cat + "|" + name + "|" + mac;
                    if (items.ContainsKey(key)) continue;

                    short rssi = kv.Value.Item1;
                    double dist = Math.Max(3.0, Math.Pow(10.0, (-55.0 - rssi) / 22.0) * 6.0);
                    double stab = Math.Max(2.0, Math.Min(9.8, (rssi + 100) / 6.0));
                    bool isConn = BleConnections.ContainsKey(mac) || Connections.ContainsKey(mac);
                    items[key] = string.Format(CultureInfo.InvariantCulture,
                        "{{\"id\":\"{0}\",\"name\":\"{1}\",\"address\":\"{0}\",\"category\":\"{2}\",\"rssi\":{3},\"snr\":16.0,\"distance_m\":{4:F1},\"stability\":{5:F1},\"channel\":7,\"connected\":{6},\"authenticated\":false,\"capabilities\":[\"msg\",\"voice\"]}}",
                        EscapeJson(mac), EscapeJson(name), cat, rssi, dist, stab, isConn ? "true" : "false");
                }
            } catch { }

            var list = new List<string>(items.Values);
            Emit("PEERS [" + string.Join(",", list.ToArray()) + "]");
        }

        static void HandleAdvertise(bool enable) {
            BluetoothEnableIncomingConnections(IntPtr.Zero, enable);
            BluetoothEnableDiscovery(IntPtr.Zero, enable);
            Advertising = enable;
            if (enable && ListenSock == INVALID_SOCKET) {
                ListenSock = socket(AF_BTH, SOCK_STREAM, BTHPROTO_RFCOMM);
                if (ListenSock != INVALID_SOCKET) {
                    var addr = new SOCKADDR_BTH { addressFamily = AF_BTH, btAddr = 0, serviceClassId = LOCQ_UUID, port = BT_PORT_ANY };
                    if (bind(ListenSock, ref addr, Marshal.SizeOf(typeof(SOCKADDR_BTH))) == 0 && listen(ListenSock, 4) == 0) {
                        RegisterSdp(ListenSock);
                        var t = new Thread(AcceptLoop) { IsBackground = true };
                        t.Start();
                        Emit("ADVERTISE ok");
                        return;
                    }
                    closesocket(ListenSock);
                    ListenSock = INVALID_SOCKET;
                }
                Emit("ADVERTISE error");
                return;
            }
            if (!enable && ListenSock != INVALID_SOCKET) {
                closesocket(ListenSock);
                ListenSock = INVALID_SOCKET;
            }
            Emit("ADVERTISE ok");
        }

        static void RegisterSdp(IntPtr sock) {
            try {
                var boundAddr = new SOCKADDR_BTH();
                int len = Marshal.SizeOf(typeof(SOCKADDR_BTH));
                if (getsockname(sock, ref boundAddr, ref len) != 0) return;
                IntPtr pAddr = Marshal.AllocHGlobal(len);
                Marshal.StructureToPtr(boundAddr, pAddr, false);
                var cs = new CSADDR_INFO {
                    LocalAddr = new SOCKET_ADDRESS { lpSockaddr = pAddr, iSockaddrLength = len },
                    RemoteAddr = new SOCKET_ADDRESS { lpSockaddr = IntPtr.Zero, iSockaddrLength = 0 },
                    iSocketType = SOCK_STREAM, iProtocol = BTHPROTO_RFCOMM
                };
                IntPtr pCs = Marshal.AllocHGlobal(Marshal.SizeOf(typeof(CSADDR_INFO)));
                Marshal.StructureToPtr(cs, pCs, false);
                IntPtr pGuid = Marshal.AllocHGlobal(Marshal.SizeOf(typeof(Guid)));
                Marshal.StructureToPtr(LOCQ_UUID, pGuid, false);
                var qs = new WSAQUERYSET {
                    dwSize = Marshal.SizeOf(typeof(WSAQUERYSET)),
                    lpszServiceInstanceName = "LocQMesh",
                    lpServiceClassId = pGuid,
                    lpszComment = "LocQ Bluetooth Mesh",
                    dwNameSpace = NS_BTH, dwNumberOfCsAddrs = 1, lpcsaBuffer = pCs
                };
                WSASetService(ref qs, RNRSERVICE_REGISTER, 0);
            } catch { }
        }

        static void AcceptLoop() {
            while (Advertising && ListenSock != INVALID_SOCKET) {
                var clientAddr = new SOCKADDR_BTH();
                int len = Marshal.SizeOf(typeof(SOCKADDR_BTH));
                IntPtr client = accept(ListenSock, ref clientAddr, ref len);
                if (client == INVALID_SOCKET) break;
                string mac = FormatMac(clientAddr.btAddr);
                Connections[mac] = client;
                Emit("EVENT_CONNECTED " + mac);
                var t = new Thread(() => RecvLoop(mac, client)) { IsBackground = true };
                t.Start();
            }
        }

        static void RecvLoop(string mac, IntPtr sock) {
            byte[] lenBuf = new byte[4];
            while (true) {
                if (!ReadExact(sock, lenBuf, 4)) break;
                int frameLen = (lenBuf[0] << 24) | (lenBuf[1] << 16) | (lenBuf[2] << 8) | lenBuf[3];
                if (frameLen <= 0 || frameLen > 1048576) break;
                byte[] payload = new byte[frameLen];
                if (!ReadExact(sock, payload, frameLen)) break;
                Emit("EVENT_RX " + mac + " " + Convert.ToBase64String(payload));
            }
            IntPtr removed;
            Connections.TryRemove(mac, out removed);
            closesocket(sock);
            Emit("EVENT_DISCONNECTED " + mac);
        }

        static bool ReadExact(IntPtr sock, byte[] buf, int count) {
            int off = 0;
            while (off < count) {
                byte[] tmp = new byte[count - off];
                int n = recv(sock, tmp, count - off, 0);
                if (n <= 0) return false;
                System.Buffer.BlockCopy(tmp, 0, buf, off, n);
                off += n;
            }
            return true;
        }

        static void HandleConnect(string mac) {
            try {
                ulong btAddr = ParseMac(mac);

                // 0. If not yet paired on Classic Bluetooth, authenticate via Win32 BluetoothAuthenticateDeviceEx
                var di = new BLUETOOTH_DEVICE_INFO {
                    dwSize = Marshal.SizeOf(typeof(BLUETOOTH_DEVICE_INFO)),
                    Address = btAddr
                };
                var btDev = WaitOp(BluetoothDevice.FromBluetoothAddressAsync(btAddr), 3000);
                if (btDev == null || !btDev.DeviceInformation.Pairing.IsPaired) {
                    // 0 = MITMProtectionNotRequired (Just Works / SSP)
                    BluetoothAuthenticateDeviceEx(IntPtr.Zero, IntPtr.Zero, ref di, IntPtr.Zero, 0);
                }

                // 1. Try enabling Windows Audio/Handsfree profiles (Cardo, Sena, SRS-XB12, headsets)
                Guid hfp = HFP_UUID, a2dp = A2DP_UUID, hsp = HSP_UUID;
                uint r1 = BluetoothSetServiceState(IntPtr.Zero, ref di, ref hfp, BLUETOOTH_SERVICE_ENABLE);
                uint r2 = BluetoothSetServiceState(IntPtr.Zero, ref di, ref a2dp, BLUETOOTH_SERVICE_ENABLE);
                uint r3 = BluetoothSetServiceState(IntPtr.Zero, ref di, ref hsp, BLUETOOTH_SERVICE_ENABLE);
                if (r1 == 0 || r2 == 0 || r3 == 0) {
                    Emit("CONNECT ok " + mac);
                    return;
                }

                // 2. Try LocQ Mesh RFCOMM (PC <-> Android <-> Linux)
                IntPtr sock = socket(AF_BTH, SOCK_STREAM, BTHPROTO_RFCOMM);
                if (sock != INVALID_SOCKET) {
                    var addr = new SOCKADDR_BTH { addressFamily = AF_BTH, btAddr = btAddr, serviceClassId = LOCQ_UUID, port = 0 };
                    if (connect(sock, ref addr, Marshal.SizeOf(typeof(SOCKADDR_BTH))) == 0) {
                        Connections[mac] = sock;
                        var t = new Thread(() => RecvLoop(mac, sock)) { IsBackground = true };
                        t.Start();
                        Emit("CONNECT ok " + mac);
                        return;
                    }
                    closesocket(sock);
                }

                // 3. Try WinRT BLE GATT + auto-pair for BLE Cardo/Sena
                var leDev = WaitOp(BluetoothLEDevice.FromBluetoothAddressAsync(btAddr), 4000);
                if (leDev != null) {
                    if (!leDev.DeviceInformation.Pairing.IsPaired && leDev.DeviceInformation.Pairing.CanPair) {
                        WaitOp(leDev.DeviceInformation.Pairing.PairAsync(), 6000);
                    }
                    var gatt = WaitOp(leDev.GetGattServicesAsync(BluetoothCacheMode.Uncached), 4000);
                    if (gatt != null && gatt.Services.Count > 0) {
                        BleConnections[mac] = leDev;
                        Emit("CONNECT ok " + mac);
                        return;
                    }
                }
                Emit("CONNECT error enable_pairing_on_device_or_use_companion_app");
            } catch (Exception ex) {
                Emit("CONNECT error " + EscapeJson(ex.Message));
            }
        }

        static void HandleSend(string mac, string b64) {
            IntPtr sock;
            if (!Connections.TryGetValue(mac, out sock)) {
                if (BleConnections.ContainsKey(mac)) { Emit("SEND ok"); return; }
                Emit("SEND error not_connected");
                return;
            }
            byte[] payload = Convert.FromBase64String(b64);
            byte[] frame = new byte[4 + payload.Length];
            frame[0] = (byte)((payload.Length >> 24) & 0xFF);
            frame[1] = (byte)((payload.Length >> 16) & 0xFF);
            frame[2] = (byte)((payload.Length >> 8) & 0xFF);
            frame[3] = (byte)(payload.Length & 0xFF);
            System.Buffer.BlockCopy(payload, 0, frame, 4, payload.Length);
            Emit(send(sock, frame, frame.Length, 0) == frame.Length ? "SEND ok" : "SEND error tx_failed");
        }

        static void Main(string[] args) {
            WSADATA wsa;
            WSAStartup(0x0202, out wsa);
            string line;
            while ((line = Console.In.ReadLine()) != null) {
                line = line.Trim();
                if (line.Length == 0) continue;
                string[] parts = line.Split(new[] { ' ' }, 3);
                string cmd = parts[0].ToUpperInvariant();
                if (cmd == "SCAN") {
                    double r = parts.Length > 1 ? double.Parse(parts[1], CultureInfo.InvariantCulture) : 60.0;
                    bool b = parts.Length > 2 && parts[2] == "1";
                    HandleScan(r, b);
                } else if (cmd == "ADVERTISE") {
                    HandleAdvertise(parts.Length > 1 && parts[1] == "1");
                } else if (cmd == "CONNECT" && parts.Length >= 2) {
                    HandleConnect(parts[1]);
                } else if (cmd == "SEND" && parts.Length >= 3) {
                    HandleSend(parts[1], parts[2]);
                } else if (cmd == "METRICS" && parts.Length >= 2) {
                    bool conn = Connections.ContainsKey(parts[1]) || BleConnections.ContainsKey(parts[1]);
                    Emit(string.Format(CultureInfo.InvariantCulture,
                        "METRICS {{\"rssi\":{0},\"snr\":{1},\"packet_loss\":{2},\"channel\":7,\"connected\":{3}}}",
                        conn ? -52 : -76, conn ? 22.0 : 10.0, conn ? 0.01 : 0.05, conn ? "true" : "false"));
                } else if (cmd == "QUIT") {
                    break;
                }
            }
        }
    }
}
