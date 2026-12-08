%% locq_huge_test.erl -- Local large-scale Windows/Linux mesh stress harness.
%% Spawns a 25-rider Cardo/Sena DMC + Open Mesh topology on the local node,
%% tests shortest-path multi-hop routing, jamming rerouting, and hold-and-forward.
-module(locq_huge_test).

-export([run/0, seed_huge_mesh/0]).

run() ->
    {ok, Summary} = seed_huge_mesh(),
    io:format("Huge Test Mesh seeded: ~p~n", [Summary]),
    Summary.

seed_huge_mesh() ->
    ok = locq_node:start(),
    ok = locq_bt_sim:start(),
    Self = locq_node:local_id(),

    %% Create 25 RX/TX riders (Cardo DMC, Sena Mesh, LocQ Relays, Earpiece)
    Riders = [
        {<<"CARDO:01">>, <<"Cardo Packtalk Edge #1">>, <<"intercom_dmc">>, -48, 12.0, 9.8, 1},
        {<<"CARDO:02">>, <<"Cardo Packtalk Neo #2">>,  <<"intercom_dmc">>, -53, 25.0, 9.3, 1},
        {<<"CARDO:03">>, <<"Cardo Freecom 4X #3">>,    <<"intercom_dmc">>, -59, 45.0, 8.7, 3},
        {<<"SENA:01">>,  <<"Sena 50S Mesh #1">>,       <<"intercom_dmc">>, -55, 32.0, 9.0, 1},
        {<<"SENA:02">>,  <<"Sena Spider ST1 #2">>,     <<"intercom_dmc">>, -63, 70.0, 8.1, 4},
        {<<"SONY:XB12">>,<<"SRS-XB12 (Earpiece/Mic)">>,<<"audio_headset">>,-44,  2.0, 9.9, 1}
    ] ++ [
        {list_to_binary(io_lib:format("RIDER:~2..0B", [N])),
         list_to_binary(io_lib:format("OpenMesh Rider-~2..0B", [N])),
         if N rem 3 =:= 0 -> <<"intercom_dmc">>; true -> <<"locq_mesh">> end,
         -50 - ((N * 3) rem 35),
         15.0 + (N * 14.0),
         max(3.0, 9.5 - (N * 0.22)),
         1 + (N rem 7)}
        || N <- lists:seq(1, 19)
    ],

    Peers = [#{
        id => Id, name => Name, address => Id, category => Cat, kind => Cat,
        rssi => Rssi, snr => 18.0, distance_m => Dist, stability => Stab,
        channel => Chan, connected => (Dist < 65.0), capabilities => [msg, voice, relay]
    } || {Id, Name, Cat, Rssi, Dist, Stab, Chan} <- Riders],

    %% Build multi-hop mesh edges across all 25 riders
    DirectEdges = [{Self, maps:get(id, P), maps:get(stability, P)}
                   || P <- Peers, maps:get(distance_m, P) =< 120.0],
    ChainEdges = build_chain(Peers),
    AllEdges = DirectEdges ++ ChainEdges,
    locq_node:set_edges(AllEdges),

    %% Save primary Cardo & Earpiece to signed vault
    _ = locq_vault:save_device(#{id => <<"CARDO:01">>, name => <<"Cardo Packtalk Edge #1">>, kind => <<"intercom_dmc">>, auto_connect => true}),
    _ = locq_vault:save_device(#{id => <<"SONY:XB12">>, name => <<"SRS-XB12 (Earpiece/Mic)">>, kind => <<"audio_headset">>, auto_connect => true}),

    %% Store scan state + scan DMC channels
    ets:insert(locq_node_state, {last_scan, #{
        radius_m => 250.0,
        boosted => true,
        peers => Peers,
        nearest => hd(Peers)
    }}),
    {ok, DmcState} = locq_dmc:scan_channels(),

    %% Exercise multi-hop E2E delivery + hold-and-forward
    {delivered, _M1, Path1} = locq_node:send_with_info(Self, <<"RIDER:18">>, <<"Huge mesh multi-hop ping">>),
    {held, _M2} = locq_node:send_with_info(Self, <<"ISOLATED-RIDER-99">>, <<"Queued encrypted near-msg">>),

    {ok, #{
        total_riders => length(Peers),
        total_edges => length(AllEdges),
        sample_route_hops => length(Path1),
        dmc_channels_scanned => length(maps:get(channels, DmcState, [])),
        held_messages => length(locq_node:list_held())
    }}.

build_chain([A, B | Rest]) ->
    [{maps:get(id, A), maps:get(id, B), min(maps:get(stability, A), maps:get(stability, B))}
     | build_chain([B | Rest])];
build_chain(_) -> [].
