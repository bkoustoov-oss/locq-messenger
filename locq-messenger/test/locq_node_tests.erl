-module(locq_node_tests).
-include_lib("eunit/include/eunit.hrl").

node_setup() ->
    _ = locq_store:start(),
    locq_node:set_edges([{<<"A">>, <<"B">>, 1.0}]).

send_delivers_test() ->
    node_setup(),
    {delivered, M} = locq_node:send(<<"A">>, <<"B">>, <<"hi">>),
    ?assert(locq_msg:is_delivered(M)).

send_holds_test() ->
    node_setup(),
    {held, M} = locq_node:send(<<"A">>, <<"C">>, <<"hi">>),
    ?assert(locq_store:get(locq_msg:id(M)) =/= undefined),
    %% clean up the held message
    _ = locq_store:release(locq_msg:id(M)).

forward_test() ->
    node_setup(),
    {held, M} = locq_node:send(<<"A">>, <<"C">>, <<"hi">>),
    ?assertEqual(1, length(locq_node:list_held())),
    locq_node:set_edges([{<<"A">>, <<"B">>, 1.0}, {<<"B">>, <<"C">>, 1.0}]),
    locq_node:forward_held(),
    ?assertEqual([], locq_node:list_held()).
