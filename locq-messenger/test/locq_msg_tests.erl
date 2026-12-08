-module(locq_msg_tests).
-include_lib("eunit/include/eunit.hrl").

test_new() ->
    M = locq_msg:new(<<"m1">>, <<"A">>, <<"B">>, <<"plain">>),
    ?assertEqual(<<"m1">>, locq_msg:id(M)),
    ?assertEqual(<<"A">>, locq_msg:from(M)),
    ?assertEqual(<<"B">>, locq_msg:to(M)),
    ?assertEqual(<<"plain">>, locq_msg:payload(M)),
    ?assert(locq_msg:is_held(M)),
    ?assertEqual(0, locq_msg:hops(M)).

test_status_transitions() ->
    M = locq_msg:new(<<"m1">>, <<"A">>, <<"B">>, <<>>),
    M2 = locq_msg:set_status(M, forwarded),
    ?assert(locq_msg:is_forwarded(M2)),
    M3 = locq_msg:set_status(M2, delivered),
    ?assert(locq_msg:is_delivered(M3)).

test_wipe() ->
    M = locq_msg:new(<<"m1">>, <<"A">>, <<"B">>, <<"secret">>),
    W = locq_msg:wipe(M),
    ?assertEqual(<<>>, locq_msg:payload(W)),
    ?assertEqual(undefined, locq_msg:plaintext(W)).
