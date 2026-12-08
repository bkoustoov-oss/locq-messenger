-module(locq_router_tests).
-include_lib("eunit/include/eunit.hrl").

edges_test() ->
    Edges = [{<<"A">>, <<"B">>, 5.0}, {<<"B">>, <<"C">>, 5.0}, {<<"A">>, <<"C">>, 1.0}],
    %% shortest path = direct A->C (1 hop) even though stability is lower
    {Path, Cost} = locq_router:shortest_path(<<"A">>, <<"C">>, Edges),
    ?assertEqual([<<"A">>, <<"C">>], Path),
    ?assertEqual({1, -1.0}, Cost).

stability_tiebreak_test() ->
    Edges = [{<<"A">>, <<"B">>, 5.0}, {<<"B">>, <<"D">>, 5.0},
             {<<"A">>, <<"C">>, 4.0}, {<<"C">>, <<"D">>, 4.0}],
    %% both paths have 2 hops; A-B-D has higher stability sum (10 vs 8)
    {Path, Cost} = locq_router:shortest_path(<<"A">>, <<"D">>, Edges),
    ?assertEqual([<<"A">>, <<"B">>, <<"D">>], Path),
    ?assertEqual({2, -10.0}, Cost).

no_path_test() ->
    Edges = [{<<"A">>, <<"B">>, 5.0}],
    ?assertEqual({error, no_path}, locq_router:shortest_path(<<"A">>, <<"C">>, Edges)).

next_hop_test() ->
    Path = [<<"A">>, <<"B">>, <<"C">>],
    ?assertEqual(<<"B">>, locq_router:next_hop(Path, <<"A">>)),
    ?assertEqual(<<"C">>, locq_router:next_hop(Path, <<"B">>)).
