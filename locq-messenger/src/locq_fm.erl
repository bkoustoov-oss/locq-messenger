%% locq_fm.erl -- FM Radio scanner, presets, frequency tuning, and mesh FM share.
-module(locq_fm).

-export([start/0, status/0, scan_stations/0, tune/1, play/1, stop_radio/0,
         save_preset/2, share_fm/1, set_country/1]).

-define(TAB, locq_fm_tab).

start() ->
    case ets:whereis(?TAB) of
        undefined ->
            ets:new(?TAB, [named_table, public, set]),
            ets:insert(?TAB, {state, default_state()}),
            ok;
        _ ->
            ok
    end.

default_state() ->
    #{
        playing => false,
        sharing => false,
        frequency => 98.3,
        station_name => <<"FM 98.3">>,
        stream_url => <<>>,
        country => <<"IN">>,
        stations => default_presets(),
        presets => default_presets()
    }.

default_presets() ->
    [
        #{freq => 91.1, name => <<"Radio City 91.1 FM">>, url => <<>>},
        #{freq => 93.5, name => <<"Red FM 93.5">>, url => <<>>},
        #{freq => 98.3, name => <<"Radio Mirchi 98.3 FM">>, url => <<>>},
        #{freq => 100.1, name => <<"AIR FM Gold 100.1">>, url => <<>>},
        #{freq => 104.0, name => <<"Fever 104 FM">>, url => <<>>},
        #{freq => 106.4, name => <<"AIR FM Rainbow 106.4">>, url => <<>>}
    ].

get_s() ->
    ok = start(),
    [{state, S}] = ets:lookup(?TAB, state),
    S.

put_s(S) ->
    ok = start(),
    ets:insert(?TAB, {state, S}),
    S.

status() ->
    get_s().

set_country(Code) ->
    S = get_s(),
    {ok, put_s(S#{country => Code})}.

%% Query Radio-Browser open directory for live FM stations in the area/country,
%% falling back to local presets if offline.
scan_stations() ->
    S = get_s(),
    Country = binary_to_list(maps:get(country, S, <<"IN">>)),
    Stations = case fetch_live_stations(Country) of
        {ok, Live} when Live =/= [] -> Live;
        _ -> default_presets()
    end,
    NewS = put_s(S#{stations => Stations}),
    {ok, NewS}.

fetch_live_stations(Country) ->
    _ = application:ensure_all_started(inets),
    _ = application:ensure_all_started(ssl),
    Url = "https://de1.api.radio-browser.info/json/stations/bycountrycodeexact/" ++
          Country ++ "?limit=15&order=votes&reverse=true&hidebroken=true",
    case httpc:request(get, {Url, [{"User-Agent", "LocQ-FM/1.1"}]}, [{timeout, 4000}], [{body_format, binary}]) of
        {ok, {{_, 200, _}, _, Body}} ->
            try locq_json:decode(Body) of
                List when is_list(List) ->
                    Parsed = lists:filtermap(fun(Item) ->
                        Name = maps:get(<<"name">>, Item, <<>>),
                        Stream = maps:get(<<"url_resolved">>, Item, maps:get(<<"url">>, Item, <<>>)),
                        case Stream of
                            <<>> -> false;
                            _ ->
                                Freq = extract_freq(Name, 91.1 + (erlang:phash2(Name, 160) / 10.0)),
                                {true, #{freq => Freq, name => Name, url => Stream}}
                        end
                    end, List),
                    {ok, Parsed};
                _ -> error
            catch _:_ -> error
            end;
        _ -> error
    end.

extract_freq(Name, Fallback) ->
    case re:run(Name, <<"([89][0-9]\\.[0-9]|10[0-8]\\.[0-9])">>, [{capture, all_but_first, binary}]) of
        {match, [FBin]} ->
            try binary_to_float(FBin) catch _:_ -> Fallback end;
        _ -> Fallback
    end.

tune(Freq) ->
    S = get_s(),
    Stations = maps:get(stations, S, []),
    Match = case [St || St <- Stations, abs(maps:get(freq, St, 0.0) - Freq) < 0.25] of
        [Hit | _] -> Hit;
        [] -> #{freq => Freq, name => iolist_to_binary(io_lib:format("FM ~.1f MHz", [float(Freq)])), url => <<>>}
    end,
    NewS = put_s(S#{
        frequency => maps:get(freq, Match),
        station_name => maps:get(name, Match),
        stream_url => maps:get(url, Match, <<>>),
        playing => true
    }),
    {ok, NewS}.

play(IdxOrFreq) when is_integer(IdxOrFreq) ->
    S = get_s(),
    Presets = maps:get(presets, S, []),
    case IdxOrFreq >= 1 andalso IdxOrFreq =< length(Presets) of
        true ->
            P = lists:nth(IdxOrFreq, Presets),
            {ok, put_s(S#{
                frequency => maps:get(freq, P),
                station_name => maps:get(name, P),
                stream_url => maps:get(url, P, <<>>),
                playing => true
            })};
        false ->
            tune(float(IdxOrFreq))
    end;
play(Freq) when is_float(Freq) ->
    tune(Freq).

stop_radio() ->
    S = get_s(),
    {ok, put_s(S#{playing => false, sharing => false})}.

save_preset(Slot, StationMap) when is_integer(Slot), Slot >= 1, Slot =< 6 ->
    S = get_s(),
    Presets = maps:get(presets, S, default_presets()),
    Updated = lists:map(fun({I, P}) ->
        case I =:= Slot of true -> StationMap; false -> P end
    end, lists:zip(lists:seq(1, length(Presets)), Presets)),
    {ok, put_s(S#{presets => Updated})}.

share_fm(Share) when is_boolean(Share) ->
    S = get_s(),
    {ok, put_s(S#{sharing => Share})}.
