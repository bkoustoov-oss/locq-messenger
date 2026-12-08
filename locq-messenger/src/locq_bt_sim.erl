%% locq_bt_sim.erl -- Simulated / local-field Bluetooth mesh adapter.
%% Models nearby and extended-range peers with RSSI, SNR, distance, and
%% signal stability for standard and increased-field scanning.
-module(locq_bt_sim).
-behaviour(locq_bt).

-export([start/0, reset/0, add_peer/1, remove_peer/1, peers/0,
         scan/1, connect/1, send_frame/2, link_metrics/1]).

-define(TAB, locq_bt_sim_peers).

start() ->
    case ets:whereis(?TAB) of
        undefined ->
            ets:new(?TAB, [named_table, public, set]),
            seed_default_peers(),
            ok;
        _ ->
            ok
    end.

reset() ->
    ok = start(),
    ets:delete_all_objects(?TAB),
    seed_default_peers(),
    ok.

seed_default_peers() ->
    Defaults = [
        #{id => <<"Rider-Alpha">>,   name => <<"Rider Alpha (Packtalk)">>,  distance_m => 18.0,  rssi => -48, snr => 24.5, stability => 9.6, channel => 7,  capabilities => [msg, voice, relay]},
        #{id => <<"Rider-Bravo">>,   name => <<"Rider Bravo (Packtalk)">>,  distance_m => 42.0,  rssi => -58, snr => 19.2, stability => 8.4, channel => 7,  capabilities => [msg, voice, relay]},
        #{id => <<"Relay-Charlie">>, name => <<"Relay Charlie (Mesh)">>,    distance_m => 115.0, rssi => -71, snr => 14.0, stability => 6.8, channel => 11, capabilities => [msg, voice, relay]},
        #{id => <<"Scout-Delta">>,   name => <<"Scout Delta (Extended)">>,  distance_m => 230.0, rssi => -79, snr => 10.5, stability => 5.2, channel => 11, capabilities => [msg, voice]},
        #{id => <<"Base-Echo">>,     name => <<"Base Echo (Long-Range)">>,  distance_m => 390.0, rssi => -86, snr => 8.1,  stability => 3.9, channel => 15, capabilities => [msg, relay]}
    ],
    lists:foreach(fun(P) -> ets:insert(?TAB, {maps:get(id, P), P}) end, Defaults).

add_peer(PeerMap) ->
    ok = start(),
    Id = maps:get(id, PeerMap),
    ets:insert(?TAB, {Id, PeerMap}),
    ok.

remove_peer(PeerId) ->
    ok = start(),
    ets:delete(?TAB, PeerId),
    ok.

peers() ->
    ok = start(),
    [P || {_, P} <- ets:tab2list(?TAB)].

%% Scan local section.
%% Opts: #{radius_m => number(), boosted => boolean()}
%% When boosted=true (increased field), effective range is multiplied by 2.5x
%% and weak-signal sensitivity is improved.
scan(Opts) ->
    ok = start(),
    BaseRadius = maps:get(radius_m, Opts, 60.0),
    Boosted = maps:get(boosted, Opts, false),
    EffectiveRadius = case Boosted of
        true  -> BaseRadius * 2.5;
        false -> BaseRadius
    end,
    Found = [boost_peer(P, Boosted) || P <- peers(),
                                       maps:get(distance_m, P, 999.0) =< EffectiveRadius],
    Sorted = lists:sort(fun(A, B) ->
        maps:get(stability, A, 0.0) >= maps:get(stability, B, 0.0)
    end, Found),
    {ok, Sorted}.

boost_peer(P, false) ->
    P#{in_increased_field => false};
boost_peer(P, true) ->
    Rssi = min(-35, maps:get(rssi, P, -70) + 8),
    Snr  = maps:get(snr, P, 10.0) + 4.0,
    Stab = min(10.0, maps:get(stability, P, 5.0) + 1.2),
    P#{rssi => Rssi, snr => Snr, stability => Stab, in_increased_field => true}.

connect(PeerId) ->
    ok = start(),
    case ets:lookup(?TAB, PeerId) of
        [{PeerId, P}] ->
            {ok, #{peer => PeerId, status => connected, stability => maps:get(stability, P, 5.0)}};
        [] ->
            {error, peer_not_found}
    end.

send_frame(PeerId, _Payload) ->
    ok = start(),
    case ets:lookup(?TAB, PeerId) of
        [{PeerId, _}] -> ok;
        [] -> {error, unreachable}
    end.

link_metrics(PeerId) ->
    ok = start(),
    case ets:lookup(?TAB, PeerId) of
        [{PeerId, P}] ->
            {ok, #{
                rssi => maps:get(rssi, P, -70),
                snr => maps:get(snr, P, 12.0),
                packet_loss => 0.02,
                channel => maps:get(channel, P, 7)
            }};
        [] ->
            {error, peer_not_found}
    end.
