%% locq_voicecall.erl -- Ephemeral Cardo Packtalk Edge-style voice & DMC intercom.
%% Manages 1-to-1 private calls and Dynamic Mesh Communication (DMC) group channels
%% over established Bluetooth links, and relays real ephemeral audio frames
%% between WebSocket browser clients and Bluetooth peers. Calls are never stored.
-module(locq_voicecall).

-export([start/0, join_dmc/1, leave_dmc/0, start_call/1, end_call/0,
         set_mute/1, set_ptt/1, status/0,
         register_ws/1, unregister_ws/1, broadcast_ws_audio/1, on_tx_audio/1, on_rx_audio/3]).

-define(TAB, locq_voicecall_state).

start() ->
    case ets:whereis(?TAB) of
        undefined ->
            ets:new(?TAB, [named_table, public, set]),
            ets:insert(?TAB, {state, default_state()}),
            ets:insert(?TAB, {ws_clients, []}),
            ok;
        _ ->
            ok
    end.

default_state() ->
    #{
        mode => idle,           %% idle | dmc_mesh | private_call
        dmc_channel => 1,       %% 1..15 Cardo-style DMC group channel
        peer => none,           %% binary() | none
        muted => false,
        ptt => false,           %% push-to-talk (false = open mic VOX)
        started_at => undefined
    }.

get_state() ->
    ok = start(),
    [{state, S}] = ets:lookup(?TAB, state),
    S.

put_state(S) ->
    ok = start(),
    ets:insert(?TAB, {state, S}),
    S.

join_dmc(Channel) when is_integer(Channel), Channel >= 1, Channel =< 15 ->
    S = get_state(),
    NewS = put_state(S#{
        mode => dmc_mesh,
        dmc_channel => Channel,
        peer => none,
        started_at => os:system_time(millisecond)
    }),
    {ok, NewS}.

leave_dmc() ->
    S = get_state(),
    NewS = put_state(S#{mode => idle, peer => none, started_at => undefined}),
    {ok, NewS}.

start_call(PeerId) when is_binary(PeerId) ->
    S = get_state(),
    NewS = put_state(S#{
        mode => private_call,
        peer => PeerId,
        started_at => os:system_time(millisecond)
    }),
    {ok, NewS}.

end_call() ->
    S = get_state(),
    NewS = put_state(S#{mode => idle, peer => none, started_at => undefined}),
    {ok, NewS}.

set_mute(Muted) when is_boolean(Muted) ->
    S = get_state(),
    {ok, put_state(S#{muted => Muted})}.

set_ptt(Ptt) when is_boolean(Ptt) ->
    S = get_state(),
    {ok, put_state(S#{ptt => Ptt})}.

status() ->
    get_state().

register_ws(Pid) ->
    ok = start(),
    Clients = case ets:lookup(?TAB, ws_clients) of
        [{ws_clients, L}] -> [Pid | [P || P <- L, P =/= Pid, is_process_alive(P)]];
        [] -> [Pid]
    end,
    ets:insert(?TAB, {ws_clients, Clients}),
    ok.

unregister_ws(Pid) ->
    ok = start(),
    Clients = case ets:lookup(?TAB, ws_clients) of
        [{ws_clients, L}] -> [P || P <- L, P =/= Pid];
        [] -> []
    end,
    ets:insert(?TAB, {ws_clients, Clients}),
    ok.

%% Outgoing audio frame from browser mic -> send over active BT link(s).
on_tx_audio(AudioBin) ->
    S = get_state(),
    case {maps:get(mode, S), maps:get(muted, S)} of
        {idle, _} -> ok;
        {_, true} -> ok;
        {private_call, false} ->
            Peer = maps:get(peer, S),
            Frame = locq_wire:encode_voice(0, AudioBin),
            _ = locq_bt:send_frame(Peer, Frame),
            ok;
        {dmc_mesh, false} ->
            Chan = maps:get(dmc_channel, S),
            Frame = locq_wire:encode_voice(Chan, AudioBin),
            Scan = locq_node:last_scan(),
            Peers = maps:get(peers, Scan, []),
            lists:foreach(fun(P) ->
                _ = locq_bt:send_frame(maps:get(id, P), Frame)
            end, Peers),
            ok
    end.

broadcast_ws_audio(AudioBin) ->
    Clients = case ets:lookup(?TAB, ws_clients) of
        [{ws_clients, L}] -> L;
        [] -> []
    end,
    lists:foreach(fun(Pid) ->
        Pid ! {ws_audio, AudioBin}
    end, Clients),
    ok.

%% Incoming audio frame from Bluetooth peer -> forward to WebSocket browser clients.
on_rx_audio(_PeerAddr, Chan, AudioBin) ->
    S = get_state(),
    Mode = maps:get(mode, S),
    ActiveChan = maps:get(dmc_channel, S),
    ShouldPlay = (Mode =:= private_call andalso Chan =:= 0) orelse
                 (Mode =:= dmc_mesh andalso Chan =:= ActiveChan),
    case ShouldPlay of
        true -> broadcast_ws_audio(AudioBin);
        false -> ok
    end.
