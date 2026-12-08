%% locq_json.erl -- Zero-dependency JSON encoder and lightweight decoder.
%% Works across all Erlang/OTP versions without external packages.
-module(locq_json).

-export([encode/1, decode/1]).

encode(null) -> <<"null">>;
encode(undefined) -> <<"null">>;
encode(none) -> <<"null">>;
encode(true) -> <<"true">>;
encode(false) -> <<"false">>;
encode(N) when is_integer(N) -> integer_to_binary(N);
encode(F) when is_float(F) -> float_to_binary(F, [{decimals, 2}, compact]);
encode(A) when is_atom(A) -> encode(atom_to_binary(A, utf8));
encode(B) when is_binary(B) ->
    Escaped = escape_bin(B, <<>>),
    <<"\"", Escaped/binary, "\"">>;
encode(L) when is_list(L) ->
    Items = lists:join(<<",">>, [encode(X) || X <- L]),
    iolist_to_binary([<<"[">>, Items, <<"]">>]);
encode(M) when is_map(M) ->
    Pairs = lists:join(<<",">>, [
        iolist_to_binary([encode(K), <<":">>, encode(V)])
        || {K, V} <- maps:to_list(M)
    ]),
    iolist_to_binary([<<"{">>, Pairs, <<"}">>]).

escape_bin(<<>>, Acc) -> Acc;
escape_bin(<<$", Rest/binary>>, Acc) -> escape_bin(Rest, <<Acc/binary, "\\\"">>);
escape_bin(<<$\\, Rest/binary>>, Acc) -> escape_bin(Rest, <<Acc/binary, "\\\\">>);
escape_bin(<<$\n, Rest/binary>>, Acc) -> escape_bin(Rest, <<Acc/binary, "\\n">>);
escape_bin(<<$\r, Rest/binary>>, Acc) -> escape_bin(Rest, <<Acc/binary, "\\r">>);
escape_bin(<<$\t, Rest/binary>>, Acc) -> escape_bin(Rest, <<Acc/binary, "\\t">>);
escape_bin(<<C, Rest/binary>>, Acc) -> escape_bin(Rest, <<Acc/binary, C>>).

%% Lightweight recursive-descent JSON decoder.
decode(Bin) when is_binary(Bin) ->
    {Val, _Rest} = parse_val(skip_ws(Bin)),
    Val.

skip_ws(<<C, Rest/binary>>) when C =:= $\s; C =:= $\t; C =:= $\n; C =:= $\r ->
    skip_ws(Rest);
skip_ws(Bin) ->
    Bin.

parse_val(<<${, Rest/binary>>) -> parse_obj(skip_ws(Rest), #{});
parse_val(<<$[, Rest/binary>>) -> parse_arr(skip_ws(Rest), []);
parse_val(<<$", Rest/binary>>) -> parse_str(Rest, <<>>);
parse_val(<<"true", Rest/binary>>) -> {true, Rest};
parse_val(<<"false", Rest/binary>>) -> {false, Rest};
parse_val(<<"null", Rest/binary>>) -> {null, Rest};
parse_val(Bin) -> parse_num(Bin, <<>>).

parse_obj(<<$}, Rest/binary>>, Acc) ->
    {Acc, Rest};
parse_obj(<<$", Rest/binary>>, Acc) ->
    {Key, Rest1} = parse_str(Rest, <<>>),
    <<$:, Rest2/binary>> = skip_ws(Rest1),
    {Val, Rest3} = parse_val(skip_ws(Rest2)),
    Acc1 = Acc#{Key => Val},
    case skip_ws(Rest3) of
        <<$,, Rest4/binary>> -> parse_obj(skip_ws(Rest4), Acc1);
        <<$}, Rest4/binary>> -> {Acc1, Rest4}
    end.

parse_arr(<<$], Rest/binary>>, Acc) ->
    {lists:reverse(Acc), Rest};
parse_arr(Bin, Acc) ->
    {Val, Rest} = parse_val(Bin),
    Acc1 = [Val | Acc],
    case skip_ws(Rest) of
        <<$,, Rest1/binary>> -> parse_arr(skip_ws(Rest1), Acc1);
        <<$], Rest1/binary>> -> {lists:reverse(Acc1), Rest1}
    end.

parse_str(<<$", Rest/binary>>, Acc) -> {Acc, Rest};
parse_str(<<$\\, $", Rest/binary>>, Acc) -> parse_str(Rest, <<Acc/binary, $">>);
parse_str(<<$\\, $\\, Rest/binary>>, Acc) -> parse_str(Rest, <<Acc/binary, $\\>>);
parse_str(<<$\\, $n, Rest/binary>>, Acc) -> parse_str(Rest, <<Acc/binary, $\n>>);
parse_str(<<C, Rest/binary>>, Acc) -> parse_str(Rest, <<Acc/binary, C>>).

parse_num(<<C, Rest/binary>>, Acc)
  when (C >= $0 andalso C =< $9) orelse C =:= $- orelse C =:= $. ->
    parse_num(Rest, <<Acc/binary, C>>);
parse_num(Rest, Acc) ->
    Num = case binary:match(Acc, <<".">>) of
        nomatch -> binary_to_integer(Acc);
        _ -> binary_to_float(Acc)
    end,
    {Num, Rest}.
