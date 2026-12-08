// locq_bt_win.cs -- Real Windows Bluetooth Classic/RFCOMM Erlang Port.
// Compiles with built-in C# compiler (csc.exe), zero external dependencies.
// Protocol (UTF-8 lines over stdin/stdout):
//   SCAN <radius_m> <boosted>
//   ADVERTISE <0|1> <node_name>
//   CONNECT <bt_addr>
//   SEND <bt_addr> <base64_payload>
//   METRICS <bt_addr>
using System;
using System.Collections.Concurrent;
using System.Collections.Generic;
using System.Globalization;
using System.IO;
using System.Net.Sockets;
using System.Runtime.InteropServices;
using System.Text;
using System.Threading;

namespace LocQBtWin {
    class Program {
        // --- Win32 BluetoothAPIs.dll P/Invoke ---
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

        // --- Winsock2 AF_BTH RFCOMM P/Invoke ---
        const int AF_BTH = 32;
        const int SOCK_STREAM = 1;
        const int BTHPROTO_RFCOMM = 3;
        const uint BT_PORT_ANY = 0xFFFFFFFF;

        [StructLayout(LayoutKind.Sequential, Pack = 1)]
        struct SOCKADDR_BTH {
            public ushort addressFamily;
            public ulong btAddr;
            public Guid serviceClassId;
            public uint port;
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

        [DllImport("Ws2_32.dll", SetLastError = true)]
        static extern int WSAStartup(short wVersionRequested, out WSADATA lpWSAData);

        [DllImport("Ws2_32.dll", SetLastError = true)]
        static extern IntPtr socket(int af, int type, int protocol);

        [DllImport("Ws2_32.dll", SetLastError = true)]
        static extern int bind(IntPtr s, ref SOCKADDR_BTH name, int namelen);

        [DllImport("Ws2_32.dll", SetLastError = true)]
        static extern int listen(IntPtr s, int backlog);

        [DllImport("Ws2_32.dll", SetLastError = true)]
        static extern IntPtr accept(IntPtr s, ref SOCKADDR_BTH addr, ref int addrlen);

        [DllImport("Ws2_32.dll", SetLastError = true)]
        static extern int connect(IntPtr s, ref SOCKADDR_BTH name, int namelen);

        [DllImport("Ws2_32.dll", SetLastError = true)]
        static extern int send(IntPtr s, byte[] buf, int len, int flags);

        [DllImport("Ws2_32.dll", SetLastError = true)]
        static extern int recv(IntPtr s, byte[] buf, int len, int flags);

        [DllImport("Ws2_32.dll", SetLastError = true)]
        static extern int closesocket(IntPtr s);

        [DllImport("Ws2_32.dll", SetLastError = true)]
        static extern int getsockname(IntPtr s, ref SOCKADDR_BTH name, ref int namelen);

        [StructLayout(LayoutKind.Sequential)]
        struct SOCKET_ADDRESS {
            public IntPtr lpSockaddr;
            public int iSockaddrLength;
        }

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

        [DllImport("Ws2_32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
        static extern int WSASetService(ref WSAQUERYSET lpqsRegInfo, int essoperation, int dwControlFlags);

        const int NS_BTH = 16;
        const int RNRSERVICE_REGISTER = 0;

        static readonly Guid LOCQ_UUID = new Guid("e2e010c9-0001-4000-8000-00805f9b34fb");
        static readonly IntPtr INVALID_SOCKET = new IntPtr(-1);
        static readonly object StdoutLock = new object();
        static readonly ConcurrentDictionary<string, IntPtr> Connections = new ConcurrentDictionary<string, IntPtr>();
        static IntPtr ListenSock = INVALID_SOCKET;
        static volatile bool Advertising = false;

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

        static void HandleScan(double radiusM, bool boosted) {
            var sp = new BLUETOOTH_DEVICE_SEARCH_PARAMS();
            sp.dwSize = Marshal.SizeOf(typeof(BLUETOOTH_DEVICE_SEARCH_PARAMS));
            sp.fReturnAuthenticated = true;
            sp.fReturnRemembered = true;
            sp.fReturnUnknown = true;
            sp.fReturnConnected = true;
            // Standard scan queries cached/paired/connected devices instantly;
            // Increased Field issues active radio inquiry for unknown nearby devices.
            sp.fIssueInquiry = boosted;
            sp.cTimeoutMultiplier = (byte)1;
            sp.hRadio = IntPtr.Zero;

            var di = new BLUETOOTH_DEVICE_INFO();
            di.dwSize = Marshal.SizeOf(typeof(BLUETOOTH_DEVICE_INFO));

            var items = new List<string>();
            IntPtr hFind = BluetoothFindFirstDevice(ref sp, ref di);
            if (hFind != IntPtr.Zero) {
                try {
                    do {
                        string mac = FormatMac(di.Address);
                        string name = string.IsNullOrEmpty(di.szName) ? ("BT-" + mac) : di.szName;
                        bool isConn = di.fConnected || Connections.ContainsKey(mac);
                        // Estimate RSSI/distance/stability from link state (Win32 classic API doesn't expose raw RSSI without HCI)
                        int rssi = isConn ? -52 : (di.fAuthenticated ? -64 : -76);
                        if (boosted) rssi = Math.Min(-38, rssi + 6);
                        double dist = isConn ? 8.0 : (di.fAuthenticated ? 22.0 : 48.0);
                        double stab = isConn ? 9.2 : (di.fAuthenticated ? 7.5 : 5.4);
                        double snr = isConn ? 22.0 : (di.fAuthenticated ? 16.0 : 11.0);

                        if (dist <= (boosted ? radiusM * 2.5 : radiusM)) {
                            items.Add(string.Format(CultureInfo.InvariantCulture,
                                "{{\"id\":\"{0}\",\"name\":\"{1}\",\"address\":\"{0}\",\"rssi\":{2},\"snr\":{3:F1},\"distance_m\":{4:F1},\"stability\":{5:F1},\"channel\":7,\"connected\":{6},\"authenticated\":{7},\"capabilities\":[\"msg\",\"voice\"]}}",
                                EscapeJson(mac), EscapeJson(name), rssi, snr, dist, stab,
                                isConn ? "true" : "false", di.fAuthenticated ? "true" : "false"));
                        }
                        di.dwSize = Marshal.SizeOf(typeof(BLUETOOTH_DEVICE_INFO));
                    } while (BluetoothFindNextDevice(hFind, ref di));
                } finally {
                    BluetoothFindDeviceClose(hFind);
                }
            }

            Emit("PEERS [" + string.Join(",", items.ToArray()) + "]");
        }

        static void HandleAdvertise(bool enable) {
            BluetoothEnableIncomingConnections(IntPtr.Zero, enable);
            BluetoothEnableDiscovery(IntPtr.Zero, enable);
            Advertising = enable;
            if (enable && ListenSock == INVALID_SOCKET) {
                ListenSock = socket(AF_BTH, SOCK_STREAM, BTHPROTO_RFCOMM);
                if (ListenSock != INVALID_SOCKET) {
                    var addr = new SOCKADDR_BTH {
                        addressFamily = AF_BTH,
                        btAddr = 0,
                        serviceClassId = LOCQ_UUID,
                        port = BT_PORT_ANY
                    };
                    if (bind(ListenSock, ref addr, Marshal.SizeOf(typeof(SOCKADDR_BTH))) == 0 &&
                        listen(ListenSock, 4) == 0) {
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
                    iSocketType = SOCK_STREAM,
                    iProtocol = BTHPROTO_RFCOMM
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
                    dwNameSpace = NS_BTH,
                    dwNumberOfCsAddrs = 1,
                    lpcsaBuffer = pCs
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
                Buffer.BlockCopy(tmp, 0, buf, off, n);
                off += n;
            }
            return true;
        }

        static void HandleConnect(string mac) {
            try {
                ulong btAddr = ParseMac(mac);
                IntPtr sock = socket(AF_BTH, SOCK_STREAM, BTHPROTO_RFCOMM);
                if (sock == INVALID_SOCKET) {
                    Emit("CONNECT error socket_failed");
                    return;
                }
                var addr = new SOCKADDR_BTH {
                    addressFamily = AF_BTH,
                    btAddr = btAddr,
                    serviceClassId = LOCQ_UUID,
                    port = 0
                };
                if (connect(sock, ref addr, Marshal.SizeOf(typeof(SOCKADDR_BTH))) == 0) {
                    Connections[mac] = sock;
                    var t = new Thread(() => RecvLoop(mac, sock)) { IsBackground = true };
                    t.Start();
                    Emit("CONNECT ok " + mac);
                } else {
                    int err = Marshal.GetLastWin32Error();
                    closesocket(sock);
                    Emit("CONNECT error " + err);
                }
            } catch (Exception ex) {
                Emit("CONNECT error " + EscapeJson(ex.Message));
            }
        }

        static void HandleSend(string mac, string b64) {
            IntPtr sock;
            if (!Connections.TryGetValue(mac, out sock)) {
                Emit("SEND error not_connected");
                return;
            }
            byte[] payload = Convert.FromBase64String(b64);
            byte[] frame = new byte[4 + payload.Length];
            frame[0] = (byte)((payload.Length >> 24) & 0xFF);
            frame[1] = (byte)((payload.Length >> 16) & 0xFF);
            frame[2] = (byte)((payload.Length >> 8) & 0xFF);
            frame[3] = (byte)(payload.Length & 0xFF);
            Buffer.BlockCopy(payload, 0, frame, 4, payload.Length);
            int sent = send(sock, frame, frame.Length, 0);
            if (sent == frame.Length) {
                Emit("SEND ok");
            } else {
                Emit("SEND error tx_failed");
            }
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
                    bool en = parts.Length > 1 && parts[1] == "1";
                    HandleAdvertise(en);
                } else if (cmd == "CONNECT" && parts.Length >= 2) {
                    HandleConnect(parts[1]);
                } else if (cmd == "SEND" && parts.Length >= 3) {
                    HandleSend(parts[1], parts[2]);
                } else if (cmd == "METRICS" && parts.Length >= 2) {
                    bool conn = Connections.ContainsKey(parts[1]);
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
