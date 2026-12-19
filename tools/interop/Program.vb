Option Strict On
Imports System.IO
Imports System.Net.Http
Imports System.Security.Cryptography
Imports System.Threading
Imports System.Threading.Tasks
Imports MovieRoom

Namespace Interop
    ' Test partner for the Android app's interop tests: the Windows app's own Core code, driven from the command line.
    Module Program
        Sub Say(s As String)
            Console.WriteLine(s)
            Console.Out.Flush()
        End Sub

        Function Main(args As String()) As Integer
            Try
                Select Case args(0)
                    Case "ntfy"
                        Dim n As New FakeNtfy()
                        Say("NTFY " & n.Url)
                        Console.In.ReadToEnd()
                    Case "servers-export"
                        Dim list As New System.Collections.Generic.List(Of SignalServerEntry) From {
                            New SignalServerEntry With {.Name = AppSettings.DefaultServerName, .Url = AppSettings.DefaultServer},
                            New SignalServerEntry With {.Name = "My Oracle server", .Url = "http://203.0.113.10:8085/"}}
                        Say("SERVERS " & Convert.ToBase64String(System.Text.Encoding.UTF8.GetBytes(AppSettings.ExportServers(list))))
                    Case "servers-import"
                        Dim back = AppSettings.ParseServers(System.Text.Encoding.UTF8.GetString(Convert.FromBase64String(args(1))))
                        Say("PARSED " & String.Join(" | ", back.ConvertAll(Function(x) x.Name & "=" & x.Url)))
                    Case "kcp-host" : RunKcpHost(args).GetAwaiter().GetResult()
                    Case "host" : RunHost(args)
                    Case "join" : RunJoin(args).GetAwaiter().GetResult()
                End Select
                Return 0
            Catch ex As Exception
                Say("ERROR " & ex.GetType().Name & ": " & ex.Message.Replace(vbLf, " "))
                Return 1
            End Try
        End Function

        ' kcp-host <peerPort>: a host end of the UDP link only (no punching), for the latency test through a slow relay.
        ' Answers "ping" with "pong" and, after "start", sends movie data as fast as the link takes it.
        Async Function RunKcpHost(args As String()) As Task
            Dim udp As New System.Net.Sockets.UdpClient(New System.Net.IPEndPoint(System.Net.IPAddress.Loopback, 0))
            Say("PORT " & CType(udp.Client.LocalEndPoint, System.Net.IPEndPoint).Port)
            Dim peer As New System.Net.IPEndPoint(System.Net.IPAddress.Loopback, Integer.Parse(args(1)))
            Dim link As Stream = UdpLink.OpenStream(udp, peer, "LATENCYTEST")
            Dim key As Byte() = RoomCode.RoomKey("K7PQ-2XMD", "")
            Dim pc As PeerConnection = Await SecureChannel.HandshakeAsync(link, PeerRole.Host, key, CancellationToken.None)
            Dim started As Boolean = False
            AddHandler pc.JsonReceived, Sub(p, m)
                                            Select Case Json.Str(m, "t")
                                                Case "ping"
                                                    Dim r = Json.Msg("pong") : r("c") = Json.Int(m, "c") : p.SendJson(r)
                                                Case "start"
                                                    If started Then Return
                                                    started = True
                                                    Task.Run(Async Function()
                                                                 Dim n As Long = 0
                                                                 While Not p.IsClosed
                                                                     Dim f(16 + 65535) As Byte
                                                                     Try
                                                                         Await p.SendDataAsync(f, CancellationToken.None)
                                                                     Catch
                                                                         Exit While
                                                                     End Try
                                                                     n += 1
                                                                 End While
                                                             End Function)
                                            End Select
                                        End Sub
            pc.Start()
            Say("READY")
            Console.In.ReadToEnd()
            pc.Close("done")
        End Function

        ' host <signal> <stream|sync> <password> <file> <routersOnly 0|1>
        Sub RunHost(args As String())
            Dim opt As New HostOptions With {.Mode = If(args(2) = "sync", RoomMode.Sync, RoomMode.Stream), .Password = If(args(3) = "-", "", args(3)),
                                             .LocalOnly = True, .TestRoutersOnly = args(5) = "1", .SignalServer = args(1), .Port = 0, .ShowOnLan = False}
            Dim h As New HostRoom("WinHost", opt)
            AddHandler h.ChatReceived, Sub(name, text, isMe)
                                           Say("CHAT " & name & "|" & text)
                                           If Not isMe Then h.SendChat("pong:" & text)
                                       End Sub
            AddHandler h.ActivityReceived, Sub(t) Say("ACT " & t)
            AddHandler h.PlaybackChanged, Sub()
                                              Dim pb = h.CurrentPlayback()
                                              Say("PB " & pb.Playing & " " & pb.Position.ToString("0.0", Globalization.CultureInfo.InvariantCulture))
                                          End Sub
            AddHandler h.VoiceReceived, Sub(id, data) Say("VOICE " & data.Length)
            h.StartAsync().GetAwaiter().GetResult()
            h.AddFiles({args(4)})
            h.SetSubtitleFile(Path.ChangeExtension(args(4), ".srt"))
            Say("CODE " & h.Code)
            Say("INVITE " & h.InviteText())
            Say("FP " & h.State().Playlist(0).Fingerprint)
            While True
                Dim line As String = Console.ReadLine()
                If line Is Nothing OrElse line = "quit" Then Exit While
                If line = "play" Then h.Command("play")
                If line = "pause" Then h.Command("pause")
            End While
            h.Close()
        End Sub

        ' join <signal> <codeOrInvite> <password> <udpOnly 0|1>
        Async Function RunJoin(args As String()) As Task
            Dim opt As New JoinOptions With {.CodeOrInvite = args(2), .Password = If(args(3) = "-", "", args(3)), .SignalServer = args(1), .TestUdpOnly = args(4) = "1"}
            Dim g As GuestRoom = Await GuestRoom.JoinAsync("WinGuest", opt, Sub(p) Say("PROGRESS " & p), CancellationToken.None)
            Say("JOINED " & g.ConnectedVia)
            Dim gotChat As New TaskCompletionSource(Of String)()
            AddHandler g.ChatReceived, Sub(name, text, isMe)
                                           If Not isMe Then gotChat.TrySetResult(name & "|" & text)
                                       End Sub
            Dim st = g.State()
            Say("ROOM " & st.Members.Count & " " & st.Playlist.Count & " " & g.Subtitles().Kind & " " & g.Subtitles().Name)
            g.SendChat("hello from windows")
            Dim done = Await Task.WhenAny(gotChat.Task, Task.Delay(10000))
            Say("REPLY " & If(gotChat.Task.IsCompleted, gotChat.Task.Result, "none"))
            Dim item = g.CurrentItem()
            If st.Mode = RoomMode.Stream AndAlso item IsNot Nothing Then
                Dim url As String = g.StreamUrl(item)
                Using http As New HttpClient()
                    Dim req As New HttpRequestMessage(HttpMethod.Get, url)
                    req.Headers.Range = New Headers.RangeHeaderValue(1000, 1000 + 3000000 - 1)
                    Dim resp = Await http.SendAsync(req)
                    Dim data As Byte() = Await resp.Content.ReadAsByteArrayAsync()
                    Say("STREAM " & CInt(resp.StatusCode) & " " & data.Length & " " & Convert.ToHexString(SHA256.HashData(data)).ToLowerInvariant())
                End Using
            End If
            g.Command("play")
            Await Task.Delay(1500)
            Dim pb = g.CurrentPlayback()
            Say("PB " & pb.Playing & " " & g.ClockReady)
            g.SendVoice(New Byte(639) {})
            Await Task.Delay(500)
            g.Close()
            Await Task.Delay(500)
            Say("DONE")
        End Function
    End Module
End Namespace
