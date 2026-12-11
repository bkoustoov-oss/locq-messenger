%% locq_http.erl -- HTTP/1.1 + RFC 6455 WebSocket server for LocQ Messenger UI,
%% JSON API, and real-time ephemeral voice audio streaming.
-module(locq_http).

-export([start/0, start/1, stop/0]).

-define(DEFAULT_PORT, 8080).
-define(WS_GUID, "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").

start() ->
    Port = case os:getenv("LOCQ_PORT") of
        false -> ?DEFAULT_PORT;
        Str -> list_to_integer(Str)
    end,
    start(Port).

start(Port) ->
    case whereis(locq_http_server) of
        undefined ->
            Pid = spawn(fun() ->
                ok = locq_node:start(),
                _ = locq_node:advertise(true),
                listen_loop(Port)
            end),
            register(locq_http_server, Pid),
            {ok, Pid};
        Pid ->
            {ok, Pid}
    end.

stop() ->
    case whereis(locq_http_server) of
        undefined -> ok;
        Pid -> exit(Pid, shutdown), ok
    end.

listen_loop(Port) ->
    {ok, ListenSock} = gen_tcp:listen(Port, [
        binary,
        {packet, raw},
        {active, false},
        {reuseaddr, true}
    ]),
    io:format("LocQ Messenger UI & API listening on http://localhost:~p~n", [Port]),
    accept_loop(ListenSock).

accept_loop(ListenSock) ->
    case gen_tcp:accept(ListenSock) of
        {ok, Sock} ->
            spawn(fun() -> handle_client(Sock) end),
            accept_loop(ListenSock);
        {error, closed} ->
            ok
    end.

handle_client(Sock) ->
    case read_http_request(Sock) of
        {ok, <<"GET">>, <<"/ws">>, Headers, _Body} ->
            handle_ws_upgrade(Sock, Headers);
        {ok, Method, Path, _Headers, Body} ->
            {Status, ContentType, RespBody} = route(Method, Path, Body),
            send_response(Sock, Status, ContentType, RespBody),
            gen_tcp:close(Sock);
        _ ->
            gen_tcp:close(Sock)
    end.

read_http_request(Sock) ->
    read_headers(Sock, <<>>).

read_headers(Sock, Buf) ->
    case binary:match(Buf, <<"\r\n\r\n">>) of
        {Pos, 4} ->
            HeaderPart = binary:part(Buf, 0, Pos),
            Rest = binary:part(Buf, Pos + 4, byte_size(Buf) - Pos - 4),
            [ReqLine | HeaderLines] = binary:split(HeaderPart, <<"\r\n">>, [global]),
            [Method, Path | _] = binary:split(ReqLine, <<" ">>, [global]),
            Headers = parse_headers(HeaderLines),
            ContentLen = maps:get(<<"content-length">>, Headers, 0),
            Body = read_body(Sock, Rest, ContentLen),
            {ok, Method, Path, Headers, Body};
        nomatch ->
            case gen_tcp:recv(Sock, 0, 5000) of
                {ok, Chunk} -> read_headers(Sock, <<Buf/binary, Chunk/binary>>);
                _ -> {error, closed}
            end
    end.

parse_headers(Lines) ->
    lists:foldl(fun(Line, Acc) ->
        case binary:split(Line, <<":">>) of
            [K, V] ->
                Key = string:lowercase(string:trim(binary_to_list(K))),
                Val = string:trim(binary_to_list(V)),
                case Key of
                    "content-length" -> Acc#{<<"content-length">> => list_to_integer(Val)};
                    _ -> Acc#{list_to_binary(Key) => list_to_binary(Val)}
                end;
            _ ->
                Acc
        end
    end, #{}, Lines).

read_body(_Sock, Buf, Len) when byte_size(Buf) >= Len ->
    binary:part(Buf, 0, Len);
read_body(Sock, Buf, Len) ->
    case gen_tcp:recv(Sock, 0, 5000) of
        {ok, Chunk} -> read_body(Sock, <<Buf/binary, Chunk/binary>>, Len);
        _ -> Buf
    end.

%% --- RFC 6455 WebSocket for real-time audio ---
handle_ws_upgrade(Sock, Headers) ->
    case maps:get(<<"sec-websocket-key">>, Headers, undefined) of
        undefined ->
            gen_tcp:close(Sock);
        Key ->
            Accept = base64:encode(crypto:hash(sha, <<Key/binary, ?WS_GUID>>)),
            Resp = iolist_to_binary([
                <<"HTTP/1.1 101 Switching Protocols\r\n">>,
                <<"Upgrade: websocket\r\n">>,
                <<"Connection: Upgrade\r\n">>,
                <<"Sec-WebSocket-Accept: ">>, Accept, <<"\r\n\r\n">>
            ]),
            gen_tcp:send(Sock, Resp),
            locq_voicecall:register_ws(self()),
            inet:setopts(Sock, [{active, once}]),
            ws_loop(Sock, <<>>),
            locq_voicecall:unregister_ws(self()),
            gen_tcp:close(Sock)
    end.

ws_loop(Sock, Buf) ->
    receive
        {tcp, Sock, Data} ->
            inet:setopts(Sock, [{active, once}]),
            ws_process(Sock, <<Buf/binary, Data/binary>>);
        {tcp_closed, Sock} ->
            ok;
        {tcp_error, Sock, _} ->
            ok;
        {ws_audio, AudioBin} ->
            send_ws_frame(Sock, 2, AudioBin),
            ws_loop(Sock, Buf)
    end.

ws_process(Sock, <<_Fin:1, _Rsv:3, Opcode:4, 1:1, Len7:7, Rest/binary>> = Buf) ->
    case decode_ws_len(Len7, Rest) of
        {ok, PayLen, <<MaskKey:4/binary, AfterMask/binary>>} when byte_size(AfterMask) >= PayLen ->
            Masked = binary:part(AfterMask, 0, PayLen),
            Rem = binary:part(AfterMask, PayLen, byte_size(AfterMask) - PayLen),
            Payload = unmask(Masked, MaskKey, 0, <<>>),
            case Opcode of
                8 -> ok; %% close
                9 -> send_ws_frame(Sock, 10, Payload), ws_process(Sock, Rem);
                2 -> locq_voicecall:on_tx_audio(Payload), ws_process(Sock, Rem);
                1 -> locq_voicecall:on_tx_audio(Payload), ws_process(Sock, Rem);
                _ -> ws_process(Sock, Rem)
            end;
        _ ->
            ws_loop(Sock, Buf)
    end;
ws_process(Sock, Buf) ->
    ws_loop(Sock, Buf).

decode_ws_len(126, <<Len:16, Rest/binary>>) -> {ok, Len, Rest};
decode_ws_len(127, <<Len:64, Rest/binary>>) -> {ok, Len, Rest};
decode_ws_len(Len, Rest) when Len < 126 -> {ok, Len, Rest};
decode_ws_len(_, _) -> more.

unmask(<<>>, _Mask, _I, Acc) -> Acc;
unmask(<<B:8, Rest/binary>>, Mask, I, Acc) ->
    M = binary:at(Mask, I rem 4),
    unmask(Rest, Mask, I + 1, <<Acc/binary, (B bxor M):8>>).

send_ws_frame(Sock, Opcode, Payload) ->
    Len = byte_size(Payload),
    Header = if
        Len < 126 -> <<1:1, 0:3, Opcode:4, 0:1, Len:7>>;
        Len < 65536 -> <<1:1, 0:3, Opcode:4, 0:1, 126:7, Len:16>>;
        true -> <<1:1, 0:3, Opcode:4, 0:1, 127:7, Len:64>>
    end,
    gen_tcp:send(Sock, <<Header/binary, Payload/binary>>).

send_response(Sock, Status, ContentType, Body) ->
    StatusText = case Status of
        200 -> <<"200 OK">>;
        400 -> <<"400 Bad Request">>;
        404 -> <<"404 Not Found">>;
        _   -> <<"500 Internal Server Error">>
    end,
    Len = integer_to_binary(byte_size(Body)),
    Resp = iolist_to_binary([
        <<"HTTP/1.1 ">>, StatusText, <<"\r\n">>,
        <<"Content-Type: ">>, ContentType, <<"\r\n">>,
        <<"Content-Length: ">>, Len, <<"\r\n">>,
        <<"Access-Control-Allow-Origin: *\r\n">>,
        <<"Connection: close\r\n\r\n">>,
        Body
    ]),
    gen_tcp:send(Sock, Resp).

%% --- Routing ---
route(<<"GET">>, <<"/">>, _Body) ->
    serve_ui("index.html", <<"text/html; charset=utf-8">>);
route(<<"GET">>, <<"/index.html">>, _Body) ->
    serve_ui("index.html", <<"text/html; charset=utf-8">>);
route(<<"GET">>, <<"/style.css">>, _Body) ->
    serve_ui("style.css", <<"text/css; charset=utf-8">>);
route(<<"GET">>, <<"/app.js">>, _Body) ->
    serve_ui("app.js", <<"application/javascript; charset=utf-8">>);
route(<<"GET">>, <<"/logo.svg">>, _Body) ->
    serve_ui("logo.svg", <<"image/svg+xml">>);

route(<<"GET">>, <<"/api/state">>, _Body) ->
    json_ok(build_state());

route(<<"POST">>, <<"/api/scan">>, Body) ->
    Params = decode_map(Body),
    Radius = to_float(maps:get(<<"radius_m">>, Params, 60)),
    Boosted = maps:get(<<"boosted">>, Params, false) =:= true,
    {ok, ScanInfo} = locq_node:scan_local(#{radius_m => Radius, boosted => Boosted}),
    json_ok(ScanInfo#{edges => format_edges(locq_node:edges())});

route(<<"POST">>, <<"/api/connect">>, Body) ->
    Params = decode_map(Body),
    Peer = maps:get(<<"peer">>, Params, <<>>),
    case locq_node:connect_peer(Peer) of
        {ok, Info} -> json_ok(Info#{ok => true});
        {error, Reason} -> json_ok(#{ok => false, error => Reason})
    end;

route(<<"POST">>, <<"/api/advertise">>, Body) ->
    Params = decode_map(Body),
    Enable = maps:get(<<"enable">>, Params, true) =:= true,
    Res = locq_node:advertise(Enable),
    json_ok(#{ok => true, advertising => Enable, result => io_lib_bin(Res)});

route(<<"POST">>, <<"/api/identity">>, Body) ->
    Params = decode_map(Body),
    Id = maps:get(<<"id">>, Params, <<"Local-Node">>),
    ok = locq_node:set_local_id(Id),
    json_ok(#{ok => true, node_id => locq_node:local_id()});

route(<<"POST">>, <<"/api/send">>, Body) ->
    Params = decode_map(Body),
    From = maps:get(<<"from">>, Params, locq_node:local_id()),
    To   = maps:get(<<"to">>, Params, <<>>),
    Text = maps:get(<<"text">>, Params, <<>>),
    case locq_node:send_with_info(From, To, Text) of
        {delivered, Msg, Path} ->
            json_ok(#{
                status => <<"delivered">>,
                id => locq_msg:id(Msg),
                from => From,
                to => To,
                path => Path,
                self_destructed => true
            });
        {held, Msg} ->
            json_ok(#{
                status => <<"held">>,
                id => locq_msg:id(Msg),
                from => From,
                to => To,
                self_destructed => false
            })
    end;

route(<<"POST">>, <<"/api/forward">>, _Body) ->
    locq_node:forward_held(),
    json_ok(#{held => format_held(locq_node:list_held())});

route(<<"POST">>, <<"/api/inbox/burn">>, Body) ->
    Params = decode_map(Body),
    Id = maps:get(<<"id">>, Params, <<>>),
    locq_node:burn_inbox(Id),
    json_ok(#{inbox => locq_node:inbox()});

route(<<"POST">>, <<"/api/edges">>, Body) ->
    Params = decode_map(Body),
    A = maps:get(<<"from">>, Params, locq_node:local_id()),
    B = maps:get(<<"to">>, Params, <<>>),
    S = to_float(maps:get(<<"stability">>, Params, 5.0)),
    locq_node:add_edge(A, B, S),
    json_ok(#{edges => format_edges(locq_node:edges())});

route(<<"POST">>, <<"/api/edges/clear">>, _Body) ->
    locq_node:set_edges([]),
    json_ok(#{edges => []});

route(<<"POST">>, <<"/api/voice/dmc">>, Body) ->
    Params = decode_map(Body),
    Chan = maps:get(<<"channel">>, Params, 1),
    {ok, State} = locq_voicecall:join_dmc(Chan),
    json_ok(State);

route(<<"POST">>, <<"/api/voice/call">>, Body) ->
    Params = decode_map(Body),
    Peer = maps:get(<<"peer">>, Params, <<>>),
    {ok, State} = locq_voicecall:start_call(Peer),
    json_ok(State);

route(<<"POST">>, <<"/api/voice/end">>, _Body) ->
    {ok, State} = locq_voicecall:end_call(),
    json_ok(State);

route(<<"POST">>, <<"/api/voice/mute">>, Body) ->
    Params = decode_map(Body),
    Muted = maps:get(<<"muted">>, Params, false) =:= true,
    {ok, State} = locq_voicecall:set_mute(Muted),
    json_ok(State);

route(<<"POST">>, <<"/api/voice/ptt">>, Body) ->
    Params = decode_map(Body),
    Ptt = maps:get(<<"ptt">>, Params, false) =:= true,
    {ok, State} = locq_voicecall:set_ptt(Ptt),
    json_ok(State);

route(<<"POST">>, <<"/api/jam/evade">>, Body) ->
    Params = decode_map(Body),
    Link = maps:get(<<"link">>, Params, <<>>),
    {ok, Res} = locq_jamdet:evade(Link),
    json_ok(Res#{jamming => locq_jamdet:status()});

route(<<"POST">>, <<"/api/jam/clear">>, Body) ->
    Params = decode_map(Body),
    Link = maps:get(<<"link">>, Params, <<>>),
    locq_jamdet:clear_jam(Link),
    json_ok(locq_jamdet:status());

route(<<"GET">>, <<"/api/vault/devices">>, _Body) ->
    json_ok(#{devices => locq_vault:trusted_devices(), integrity => locq_integrity:status()});

route(<<"POST">>, <<"/api/vault/autoconnect">>, _Body) ->
    Connected = locq_node:auto_connect_trusted(),
    json_ok(#{reconnected => Connected});

route(<<"POST">>, <<"/api/vault/remove">>, Body) ->
    Params = decode_map(Body),
    Id = maps:get(<<"id">>, Params, <<>>),
    _ = locq_vault:remove_device(Id),
    json_ok(#{devices => locq_vault:trusted_devices()});

route(<<"POST">>, <<"/api/audio/roles">>, Body) ->
    Params = decode_map(Body),
    Ear = maps:get(<<"earpiece">>, Params, none),
    Peer = maps:get(<<"intercom_peer">>, Params, none),
    {ok, S} = locq_audio:set_roles(Ear, Peer),
    json_ok(S);

route(<<"POST">>, <<"/api/audio/music">>, Body) ->
    Params = decode_map(Body),
    Sharing = maps:get(<<"sharing">>, Params, false) =:= true,
    Source = maps:get(<<"source">>, Params, <<"YouTube Music">>),
    Level = maps:get(<<"level">>, Params, 100),
    {ok, S} = locq_audio:set_music(Sharing, Source, Level),
    json_ok(S);

route(<<"POST">>, <<"/api/audio/partial_mute">>, Body) ->
    Params = decode_map(Body),
    Level = maps:get(<<"level">>, Params, 30),
    {ok, S} = locq_audio:set_partial_mute(Level),
    json_ok(S);

route(<<"POST">>, <<"/api/audio/cancel">>, Body) ->
    Params = decode_map(Body),
    Cancel = maps:get(<<"cancel">>, Params, false) =:= true,
    {ok, S} = locq_audio:set_audio_cancel(Cancel),
    json_ok(S);

route(<<"POST">>, <<"/api/audio/call/incoming">>, Body) ->
    Params = decode_map(Body),
    Src = maps:get(<<"source">>, Params, <<"WhatsApp">>),
    Caller = maps:get(<<"caller">>, Params, <<"Unknown">>),
    {ok, S} = locq_audio:set_call(#{source => Src, caller => Caller, state => <<"ringing">>}),
    json_ok(S);

route(<<"POST">>, <<"/api/audio/call/answer">>, _Body) ->
    {ok, S} = locq_audio:answer_call(),
    json_ok(S);

route(<<"POST">>, <<"/api/audio/call/reject">>, _Body) ->
    {ok, S} = locq_audio:reject_call(),
    json_ok(S);

route(<<"POST">>, <<"/api/audio/call/mute">>, Body) ->
    Params = decode_map(Body),
    Muted = maps:get(<<"muted">>, Params, false) =:= true,
    {ok, S} = locq_audio:toggle_call_mute(Muted),
    json_ok(S);

route(<<"POST">>, <<"/api/audio/call/share">>, Body) ->
    Params = decode_map(Body),
    Share = maps:get(<<"sharing">>, Params, false) =:= true,
    {ok, S} = locq_audio:set_call_sharing(Share),
    json_ok(S);

route(<<"POST">>, <<"/api/voice/cmd">>, Body) ->
    Params = decode_map(Body),
    Cmd = maps:get(<<"cmd">>, Params, <<>>),
    {ok, S} = locq_audio:exec_voice_cmd(Cmd),
    json_ok(S);

route(<<"POST">>, <<"/api/dmc/scan">>, _Body) ->
    {ok, S} = locq_dmc:scan_channels(),
    json_ok(S);

route(<<"POST">>, <<"/api/dmc/join">>, Body) ->
    Params = decode_map(Body),
    Chan = maps:get(<<"channel">>, Params, 1),
    {ok, S} = locq_dmc:join_dmc(Chan),
    json_ok(S);

route(<<"POST">>, <<"/api/open_mesh/join">>, Body) ->
    Params = decode_map(Body),
    Chan = maps:get(<<"channel">>, Params, 1),
    {ok, S} = locq_dmc:join_open_mesh(Chan),
    json_ok(S);

route(<<"POST">>, <<"/api/dmc/leave">>, _Body) ->
    {ok, S} = locq_dmc:leave(),
    json_ok(S);

route(<<"POST">>, <<"/api/test/huge">>, _Body) ->
    {ok, Summary} = locq_huge_test:seed_huge_mesh(),
    json_ok(Summary);

route(<<"POST">>, <<"/api/dmc/autoscan">>, Body) ->
    Params = decode_map(Body),
    En = maps:get(<<"enabled">>, Params, true) =:= true,
    {ok, S} = locq_dmc:set_auto_scan(En),
    json_ok(S);

route(<<"POST">>, <<"/api/fm/scan">>, _Body) ->
    {ok, S} = locq_fm:scan_stations(),
    json_ok(S);

route(<<"POST">>, <<"/api/fm/tune">>, Body) ->
    Params = decode_map(Body),
    Freq = to_float(maps:get(<<"freq">>, Params, 98.3)),
    {ok, S} = locq_fm:tune(Freq),
    json_ok(S);

route(<<"POST">>, <<"/api/fm/preset">>, Body) ->
    Params = decode_map(Body),
    Slot = maps:get(<<"slot">>, Params, 1),
    {ok, S} = locq_fm:play(Slot),
    json_ok(S);

route(<<"POST">>, <<"/api/fm/stop">>, _Body) ->
    {ok, S} = locq_fm:stop_radio(),
    json_ok(S);

route(<<"POST">>, <<"/api/fm/share">>, Body) ->
    Params = decode_map(Body),
    Share = maps:get(<<"sharing">>, Params, false) =:= true,
    {ok, S} = locq_fm:share_fm(Share),
    json_ok(S);

route(_, _, _) ->
    {404, <<"text/plain">>, <<"Not Found">>}.

serve_ui(File, ContentType) ->
    Path = filename:join(["priv", "ui", File]),
    case file:read_file(Path) of
        {ok, Bin} -> {200, ContentType, Bin};
        {error, _} -> {404, <<"text/plain">>, <<"UI asset not found">>}
    end.

json_ok(Map) ->
    {200, <<"application/json; charset=utf-8">>, locq_json:encode(Map)}.

decode_map(<<>>) -> #{};
decode_map(Bin) ->
    try locq_json:decode(Bin) of
        M when is_map(M) -> M;
        _ -> #{}
    catch
        _:_ -> #{}
    end.

to_float(N) when is_integer(N) -> N * 1.0;
to_float(F) when is_float(F) -> F;
to_float(_) -> 1.0.

io_lib_bin(Term) ->
    list_to_binary(io_lib:format("~p", [Term])).

build_state() ->
    #{
        node_id => locq_node:local_id(),
        adapter => locq_bt:adapter(),
        native_port => locq_bt_port:available(),
        scan => locq_node:last_scan(),
        edges => format_edges(locq_node:edges()),
        held => format_held(locq_node:list_held()),
        inbox => locq_node:inbox(),
        voice => locq_voicecall:status(),
        dmc => locq_dmc:status(),
        fm => locq_fm:status(),
        audio => locq_audio:status(),
        vault => locq_vault:trusted_devices(),
        integrity => locq_integrity:status(),
        jamming => locq_jamdet:status()
    }.

format_edges(Edges) ->
    [#{from => A, to => B, stability => S} || {A, B, S} <- Edges].

format_held(Held) ->
    [#{
        id => locq_msg:id(M),
        from => locq_msg:from(M),
        to => locq_msg:to(M),
        status => locq_msg:status(M),
        created => locq_msg:created(M)
    } || M <- Held].
