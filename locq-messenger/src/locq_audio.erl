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
    case find_any(Lower, ["answer", "accept", "take call"]) of
        true -> answer_call();
        false ->
            case find_any(Lower, ["reject", "decline", "end call", "hang up"]) of
                true -> reject_call();
                false ->
                    case find_any(Lower, ["partial mute", "duck", "lower audio"]) of
                        true -> set_partial_mute(30);
                        false ->
                            case find_any(Lower, ["unmute", "full audio"]) of
                                true -> _ = set_partial_mute(100), toggle_call_mute(false);
                                false ->
                                    case find_any(Lower, ["mute", "silence"]) of
                                        true -> _ = set_partial_mute(0), toggle_call_mute(true);
                                        false ->
                                            case find_any(Lower, ["cancel audio", "noise cancel"]) of
                                                true -> set_audio_cancel(true);
                                                false ->
                                                    case find_any(Lower, ["share call"]) of
                                                        true -> set_call_sharing(true);
                                                        false ->
                                                            case find_any(Lower, ["share music", "play music"]) of
                                                                true -> S = get_s(), set_music(true, maps:get(music_source, S), maps:get(music_level, S));
                                                                false ->
                                                                    case find_any(Lower, ["stop music"]) of
                                                                        true -> S = get_s(), set_music(false, maps:get(music_source, S), maps:get(music_level, S));
                                                                        false -> {ok, (get_s())#{last_confirmation => <<"Command not recognized">>}}
                                                                    end
                                                            end
                                                    end
                                            end
                                    end
                            end
                    end
            end
    end.

find_any(_Str, []) -> false;
find_any(Str, [Sub | Rest]) ->
    case string:find(Str, Sub) of
        nomatch -> find_any(Str, Rest);
        _ -> true
    end.
