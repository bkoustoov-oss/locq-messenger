-module(locq_mesh_tests).
-include_lib("eunit/include/eunit.hrl").

scan_standard_vs_increased_field_test() ->
    ok = locq_bt_sim:reset(),
    ok = locq_bt:set_adapter(locq_bt_sim),
    {ok, Std} = locq_node:scan_local(#{radius_m => 50.0, boosted => false}),
    StdPeers = maps:get(peers, Std),
    {ok, Boosted} = locq_node:scan_local(#{radius_m => 50.0, boosted => true}),
    BoostedPeers = maps:get(peers, Boosted),
    ?assert(length(BoostedPeers) > length(StdPeers)),
    {ok, Best} = locq_node:nearest_node(#{radius_m => 50.0, boosted => true}),
    ?assertEqual(<<"Rider-Alpha">>, maps:get(id, Best)).

jamming_evasion_reroutes_test() ->
    ok = locq_node:start(),
    ok = locq_jamdet:clear_jam(<<"A->B">>),
    locq_node:set_edges([{<<"A">>, <<"B">>, 9.0}, {<<"A">>, <<"C">>, 5.0}, {<<"C">>, <<"B">>, 5.0}]),
    {ok, _} = locq_jamdet:evade(<<"A->B">>),
    Active = locq_node:active_edges(),
    ?assertEqual(2, length(Active)),
    {Path, _} = locq_router:shortest_path(<<"A">>, <<"B">>, Active),
    ?assertEqual([<<"A">>, <<"C">>, <<"B">>], Path),
    ok = locq_jamdet:clear_jam(<<"A->B">>).

voicecall_dmc_and_private_test() ->
    ok = locq_voicecall:start(),
    {ok, S1} = locq_voicecall:join_dmc(5),
    ?assertEqual(dmc_mesh, maps:get(mode, S1)),
    ?assertEqual(5, maps:get(dmc_channel, S1)),
    {ok, S2} = locq_voicecall:set_mute(true),
    ?assertEqual(true, maps:get(muted, S2)),
    {ok, S3} = locq_voicecall:start_call(<<"Rider-Alpha">>),
    ?assertEqual(private_call, maps:get(mode, S3)),
    {ok, S4} = locq_voicecall:end_call(),
    ?assertEqual(idle, maps:get(mode, S4)).

json_roundtrip_test() ->
    Map = #{<<"a">> => 1, <<"b">> => <<"hello">>, <<"c">> => true},
    Bin = locq_json:encode(Map),
    ?assertEqual(Map, locq_json:decode(Bin)).
