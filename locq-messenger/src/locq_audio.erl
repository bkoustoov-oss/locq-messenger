%% locq_audio.erl -- Dual-device audio topology (Earpiece + Remote Cardo/Sena/LocQ),
%% music sharing (YouTube Music, Amazon Music, Local Media), partial mute / ducking /
%% cancellation, and universal call control (SIM, WhatsApp, VoIP).
-module(locq_audio).

-export([start/0, status/0, set_roles/2, set_music/3, set_call/1,
         answer_call/0, reject_call/0, toggle_call_mute/1, set_call_sharing/1,
         set_partial_mute/1, set_audio_cancel/1, exec_voice_cmd/1]).

-define(TAB, locq_audio_tab).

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
        earpiece => none,
        intercom_peer => none,
        music_sharing => false,
        music_source => <<"YouTube Music">>,
        music_level => 100,
        partial_mute => 100,     %% 100 = normal, 1..99 = partial mute, 0 = muted
        audio_cancel => false,
        call_state => <<"idle">>, %% idle | ringing | active
        call_source => <<"SIM">>,
        call_caller => <<>>,
        call_muted => false,
        call_sharing => false,
        last_confirmation => <<>>
    }.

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

set_roles(Earpiece, IntercomPeer) ->
    S = get_s(),
    Msg = <<"Audio topology updated">>,
    {ok, put_s(S#{
        earpiece => Earpiece,
        intercom_peer => IntercomPeer,
        last_confirmation => Msg
    })}.

set_music(Sharing, Source, Level) ->
    S = get_s(),
    Conf = case Sharing of
        true  -> <<"Music sharing active via ", Source/binary>>;
        false -> <<"Music sharing stopped">>
    end,
    {ok, put_s(S#{
        music_sharing => Sharing,
        music_source => Source,
        music_level => Level,
        last_confirmation => Conf
    })}.

set_call(#{source := Src, caller := Caller, state := St}) ->
    S = get_s(),
    Conf = <<"Incoming ", Src/binary, " call from ", Caller/binary>>,
    {ok, put_s(S#{
        call_source => Src,
        call_caller => Caller,
        call_state => St,
        last_confirmation => Conf
    })}.

answer_call() ->
    S = get_s(),
    {ok, put_s(S#{
        call_state => <<"active">>,
        call_muted => false,
        last_confirmation => <<"Call answered">>
    })}.

reject_call() ->
    S = get_s(),
    {ok, put_s(S#{
        call_state => <<"idle">>,
        call_caller => <<>>,
        call_sharing => false,
        last_confirmation => <<"Call rejected">>
    })}.

toggle_call_mute(Muted) ->
    S = get_s(),
    Conf = case Muted of true -> <<"Call muted">>; false -> <<"Call unmuted">> end,
    {ok, put_s(S#{call_muted => Muted, last_confirmation => Conf})}.

set_call_sharing(Sharing) ->
    S = get_s(),
    Conf = case Sharing of true -> <<"Call sharing enabled">>; false -> <<"Call sharing stopped">> end,
    {ok, put_s(S#{call_sharing => Sharing, last_confirmation => Conf})}.

set_partial_mute(Pct) when is_integer(Pct), Pct >= 0, Pct =< 100 ->
    S = get_s(),
    Conf = if
        Pct =:= 0 -> <<"Audio fully muted">>;
        Pct < 100 -> <<"Partial mute active">>;
        true -> <<"Audio full volume">>
    end,
    {ok, put_s(S#{partial_mute => Pct, last_confirmation => Conf})}.

set_audio_cancel(Cancel) ->
    S = get_s(),
    Conf = case Cancel of true -> <<"Audio cancellation enabled">>; false -> <<"Audio cancellation off">> end,
    {ok, put_s(S#{audio_cancel => Cancel, last_confirmation => Conf})}.

exec_voice_cmd(CmdBin) ->
    Lower = string:lowercase(binary_to_list(CmdBin)),
    dispatch_voice_rules(Lower, voice_rules()).

voice_rules() ->
    [
        {["answer", "accept", "take call"], fun(_) -> answer_call() end},
        {["reject", "decline", "end call", "hang up"], fun(_) -> reject_call() end},
        {["partial mute", "duck", "lower audio"], fun(_) -> set_partial_mute(30) end},
        {["unmute", "full audio"], fun(_) -> _ = set_partial_mute(100), toggle_call_mute(false) end},
        {["mute", "silence"], fun(_) -> _ = set_partial_mute(0), toggle_call_mute(true) end},
        {["cancel audio", "noise cancel"], fun(_) -> set_audio_cancel(true) end},
        {["share call"], fun(_) -> set_call_sharing(true) end},
        {["share music", "play music"], fun(_) -> S = get_s(), set_music(true, maps:get(music_source, S), maps:get(music_level, S)) end},
        {["stop music"], fun(_) -> S = get_s(), set_music(false, maps:get(music_source, S), maps:get(music_level, S)) end},
        {["scan radio", "scan fm", "scan stations"], fun(_) ->
            {ok, Fm} = locq_fm:scan_stations(),
            Cnt = length(maps:get(stations, Fm, [])),
            Conf = iolist_to_binary(io_lib:format("FM scan complete: ~B stations", [Cnt])),
            {ok, put_s((get_s())#{last_confirmation => Conf})}
        end},
        {["stop radio", "stop fm", "radio off"], fun(_) ->
            _ = locq_fm:stop_radio(),
            {ok, put_s((get_s())#{last_confirmation => <<"FM radio stopped">>})}
        end},
        {["share radio", "share fm", "broadcast fm"], fun(_) ->
            {ok, Fm} = locq_fm:share_fm(true),
            StName = maps:get(station_name, Fm, <<"FM">>),
            {ok, put_s((get_s())#{last_confirmation => <<"Sharing ", StName/binary, " to mesh">>})}
        end},
        {["next station", "next fm", "skip station"], fun(_) -> fm_step_station(1) end},
        {["previous station", "prev fm", "previous fm"], fun(_) -> fm_step_station(-1) end},
        {["preset "], fun(L) -> fm_preset_cmd(L) end},
        {["tune ", "frequency "], fun(L) -> fm_tune_cmd(L) end},
        {["play radio", "play fm", "radio on", "fm on"], fun(_) ->
            {ok, Fm} = locq_fm:play(1),
            StName = maps:get(station_name, Fm, <<"FM Radio">>),
            {ok, put_s((get_s())#{last_confirmation => <<"Playing ", StName/binary>>})}
        end},
        {["join dmc", "open dmc"], fun(_) ->
            {ok, _} = locq_dmc:join_dmc(1),
            {ok, put_s((get_s())#{last_confirmation => <<"DMC channel 1 active">>})}
        end},
        {["open mesh", "join mesh"], fun(_) ->
            {ok, _} = locq_dmc:join_open_mesh(1),
            {ok, put_s((get_s())#{last_confirmation => <<"Open Mesh channel 1 active">>})}
        end},
        {["scan channels", "auto scan"], fun(_) ->
            _ = locq_dmc:scan_channels(),
            {ok, put_s((get_s())#{last_confirmation => <<"Automated channel scan complete">>})}
        end}
    ].

dispatch_voice_rules(_Lower, []) ->
    {ok, (get_s())#{last_confirmation => <<"Command not recognized">>}};
dispatch_voice_rules(Lower, [{Patterns, Handler} | Rest]) ->
    case find_any(Lower, Patterns) of
        true -> Handler(Lower);
        false -> dispatch_voice_rules(Lower, Rest)
    end.

fm_step_station(Step) ->
    Fm = locq_fm:status(),
    Stations = maps:get(stations, Fm, []),
    case Stations of
        [] -> {ok, put_s((get_s())#{last_confirmation => <<"No FM stations scanned">>})};
        _ ->
            CurFreq = maps:get(frequency, Fm, 98.3),
            N = length(Stations),
            IdxList = [I || {I, St} <- lists:zip(lists:seq(1, N), Stations),
                            abs(maps:get(freq, St, 0.0) - CurFreq) < 0.25],
            CurIdx = case IdxList of [H | _] -> H; [] -> 1 end,
            NextIdx = ((CurIdx - 1 + Step + N) rem N) + 1,
            Target = lists:nth(NextIdx, Stations),
            {ok, NewFm} = locq_fm:tune(maps:get(freq, Target)),
            StName = maps:get(station_name, NewFm, <<"FM">>),
            {ok, put_s((get_s())#{last_confirmation => <<"Tuned ", StName/binary>>})}
    end.

fm_preset_cmd(Lower) ->
    Idx = case re:run(Lower, "preset\\s*([1-6])", [{capture, all_but_first, list}]) of
        {match, [D]} -> list_to_integer(D);
        _ -> 1
    end,
    {ok, Fm} = locq_fm:play(Idx),
    StName = maps:get(station_name, Fm, <<"FM Preset">>),
    {ok, put_s((get_s())#{last_confirmation => <<"Playing preset: ", StName/binary>>})}.

fm_tune_cmd(Lower) ->
    case re:run(Lower, "([89][0-9]\\.[0-9]|10[0-8]\\.[0-9]|[89][0-9]|10[0-8])", [{capture, all_but_first, list}]) of
        {match, [NumStr]} ->
            Freq = case string:find(NumStr, ".") of
                nomatch -> float(list_to_integer(NumStr));
                _ -> list_to_float(NumStr)
            end,
            {ok, Fm} = locq_fm:tune(Freq),
            StName = maps:get(station_name, Fm, <<"FM">>),
            {ok, put_s((get_s())#{last_confirmation => <<"Tuned ", StName/binary>>})};
        _ ->
            {ok, put_s((get_s())#{last_confirmation => <<"Say frequency like 98.3">>})}
    end.

find_any(_Str, []) -> false;
find_any(Str, [Sub | Rest]) ->
    case string:find(Str, Sub) of
        nomatch -> find_any(Str, Rest);
        _ -> true
    end.
