-module(locq_store_tests).
-include_lib("eunit/include/eunit.hrl").

store_test() ->
    _ = locq_store:start(),
    M = locq_msg:new(<<"m1">>, <<"A">>, <<"B">>, <<"secret">>),
    _ = locq_store:hold(M),
    ?assertEqual(M, locq_store:get(<<"m1">>)),
    ?assertEqual(1, length(locq_store:held())),
    _ = locq_store:release(<<"m1">>),
    ?assertEqual(undefined, locq_store:get(<<"m1">>)),
    ?assertEqual([], locq_store:held()).

destroy_test() ->
    _ = locq_store:start(),
    M = locq_msg:new(<<"m1">>, <<"A">>, <<"B">>, <<"secret">>),
    _ = locq_store:hold(M),
    D = locq_store:destroy(M),
    ?assertEqual(<<>>, locq_msg:payload(D)),
    ?assertEqual(undefined, locq_msg:plaintext(D)),
    ?assertEqual([], locq_store:held()).
