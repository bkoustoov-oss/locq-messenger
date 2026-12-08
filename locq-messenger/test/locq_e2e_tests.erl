-module(locq_e2e_tests).
-include_lib("eunit/include/eunit.hrl").

seal_test() ->
    A = <<"A">>, B = <<"B">>,
    Plain = <<"hello locq">>,
    AAD = <<"m1">>,
    {CT, Tag, IV} = locq_e2e:seal(Plain, A, B, AAD),
    ?assert(is_binary(CT)),
    ?assert(is_binary(Tag)),
    ?assert(is_binary(IV)),
    ?assert(byte_size(IV) == 12),
    M = locq_msg:new(AAD, A, B, CT),
    M2 = locq_msg:set_iv(M, IV),
    M3 = locq_msg:set_tag(M2, Tag),
    M4 = locq_msg:set_aad(M3, AAD),
    ?assertMatch({ok, Plain}, locq_e2e:unseal(M4)),
    ?assertEqual(Plain, Plain).

tamper_test() ->
    A = <<"A">>, B = <<"B">>,
    Plain = <<"hello locq">>,
    AAD = <<"m1">>,
    {CT, Tag, IV} = locq_e2e:seal(Plain, A, B, AAD),
    BadCT = <<CT/binary, 0>>,
    M = locq_msg:new(AAD, A, B, BadCT),
    M2 = locq_msg:set_iv(M, IV),
    M3 = locq_msg:set_tag(M2, Tag),
    M4 = locq_msg:set_aad(M3, AAD),
    ?assertMatch({error, bad_aad}, locq_e2e:unseal(M4)).
