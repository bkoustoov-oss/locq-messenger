%% locq_bt_port.erl -- Persistent Erlang Port manager for native OS Bluetooth
%% binaries (priv/locq_bt_win.exe on Windows, priv/locq_bt_linux on Linux).
%% Handles synchronous RPC commands (SCAN, ADVERTISE, CONNECT, SEND, METRICS)
%% and asynchronous EVENT_RX / EVENT_CONNECTED / EVENT_DISCONNECTED events.
-module(locq_bt_port).

-export([start/0, available/0, scan/1, advertise/1, connect/1, send_frame/2, link_metrics/1]).

-define(PROC, locq_bt_port_srv).

available() ->
    case port_exe() of
        undefined -> false;
        Path -> filelib:is_file(Path)
    end.

port_exe() ->
    case os:type() of
        {win32, _} -> filename:join(["priv", "locq_bt_win.exe"]);
        {unix, _}  -> filename:join(["priv", "locq_bt_linux"]);
        _          -> undefined
    end.

start() ->
    case whereis(?PROC) of
        undefined ->
            case available() of
                true ->
                    Pid = spawn(fun() -> init_port() end),
                    register(?PROC, Pid),
                    {ok, Pid};
                false ->
                    {error, no_native_port}
            end;
        Pid ->
            {ok, Pid}
    end.

scan(Opts) ->
    Radius = maps:get(radius_m, Opts, 60.0),
    Boost = case maps:get(boosted, Opts, false) of true -> 1; false -> 0 end,
    Cmd = io_lib:format("SCAN ~.1f ~B", [float(Radius), Boost]),
    case call(lists:flatten(Cmd), 25000) of
        {ok, "PEERS " ++ JsonStr} ->
            Peers = locq_json:decode(list_to_binary(JsonStr)),
            {ok, [normalize_peer(P) || P <- Peers]};
        Err ->
            Err
    end.

advertise(Enable) ->
    Flag = case Enable of true -> 1; false -> 0 end,
    Cmd = io_lib:format("ADVERTISE ~B", [Flag]),
    call(lists:flatten(Cmd), 5000).

connect(PeerAddr) ->
    Cmd = io_lib:format("CONNECT ~s", [binary_to_list(PeerAddr)]),
    case call(lists:flatten(Cmd), 15000) of
        {ok, "CONNECT ok " ++ _} -> {ok, #{peer => PeerAddr, status => connected}};
        {ok, "CONNECT error " ++ Reason} -> {error, list_to_binary(Reason)};
        Err -> Err
    end.

send_frame(PeerAddr, Payload) ->
    B64 = binary_to_list(base64:encode(Payload)),
    Cmd = io_lib:format("SEND ~s ~s", [binary_to_list(PeerAddr), B64]),
    case call(lists:flatten(Cmd), 10000) of
        {ok, "SEND ok"} -> ok;
        {ok, "SEND error " ++ Reason} -> {error, list_to_binary(Reason)};
        Err -> Err
    end.

link_metrics(PeerAddr) ->
    Cmd = io_lib:format("METRICS ~s", [binary_to_list(PeerAddr)]),
    case call(lists:flatten(Cmd), 5000) of
        {ok, "METRICS " ++ JsonStr} ->
            M = locq_json:decode(list_to_binary(JsonStr)),
            {ok, #{
                rssi => maps:get(<<"rssi">>, M, -70),
                snr => maps:get(<<"snr">>, M, 12.0),
                packet_loss => maps:get(<<"packet_loss">>, M, 0.02),
                channel => maps:get(<<"channel">>, M, 7)
            }};
        Err ->
            Err
    end.

normalize_peer(P) ->
    #{
        id => maps:get(<<"id">>, P, <<"unknown">>),
        name => maps:get(<<"name">>, P, <<"Unknown">>),
        address => maps:get(<<"address">>, P, <<"00:00:00:00:00:00">>),
        category => maps:get(<<"category">>, P, <<"audio_headset">>),
        rssi => maps:get(<<"rssi">>, P, -75),
        snr => maps:get(<<"snr">>, P, 12.0),
        distance_m => maps:get(<<"distance_m">>, P, 30.0),
        stability => maps:get(<<"stability">>, P, 5.0),
        channel => maps:get(<<"channel">>, P, 7),
        connected => maps:get(<<"connected">>, P, false),
        capabilities => [msg, voice]
    }.

call(Cmd, Timeout) ->
    case start() of
        {ok, Pid} ->
            Ref = make_ref(),
            Pid ! {rpc, self(), Ref, Cmd},
            receive
                {rpc_reply, Ref, Res} -> Res
            after Timeout ->
                {error, timeout}
            end;
        Err ->
            Err
    end.

init_port() ->
    Exe = port_exe(),
    Port = open_port({spawn_executable, Exe}, [
        {line, 65536},
        use_stdio,
        exit_status
    ]),
    loop(Port, undefined).

loop(Port, Waiter) ->
    receive
        {rpc, From, Ref, Cmd} ->
            port_command(Port, [Cmd, "\n"]),
            loop(Port, {From, Ref});
        {Port, {data, {eol, Line}}} ->
            handle_line(Line, Port, Waiter);
        {Port, {exit_status, _Code}} ->
            ok
    end.

handle_line("EVENT_RX " ++ Rest, Port, Waiter) ->
    case string:split(Rest, " ", leading) of
        [Addr, B64] ->
            Frame = base64:decode(list_to_binary(B64)),
            spawn(fun() -> locq_wire:handle_incoming(list_to_binary(Addr), Frame) end);
        _ ->
            ok
    end,
    loop(Port, Waiter);
handle_line("EVENT_CONNECTED " ++ _Addr, Port, Waiter) ->
    loop(Port, Waiter);
handle_line("EVENT_DISCONNECTED " ++ _Addr, Port, Waiter) ->
    loop(Port, Waiter);
handle_line(Line, Port, {From, Ref}) ->
    From ! {rpc_reply, Ref, {ok, Line}},
    loop(Port, undefined);
handle_line(_Line, Port, undefined) ->
    loop(Port, undefined).
