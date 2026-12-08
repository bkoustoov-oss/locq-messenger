%% locq_jamdet.erl -- Jamming / RF interference detector and evasion.
%% Evaluates link metrics (SNR, RSSI, packet loss) to detect jammed links,
%% switches to clean RF channels, and marks jammed edges for rerouting.
-module(locq_jamdet).

-export([start/0, is_jammed/1, evaluate/2, evade/1,
         active_channel/0, set_channel/1, jammed_links/0, clear_jam/1, status/0]).

-define(TAB, locq_jamdet_state).

start() ->
    case ets:whereis(?TAB) of
        undefined ->
            ets:new(?TAB, [named_table, public, set]),
            ets:insert(?TAB, {channel, 7}),
            ets:insert(?TAB, {jammed, []}),
            ets:insert(?TAB, {evasion_count, 0}),
            ok;
        _ ->
            ok
    end.

is_jammed(Metrics) ->
    Snr  = maps:get(snr, Metrics, 15.0),
    Loss = maps:get(packet_loss, Metrics, 0.0),
    Rssi = maps:get(rssi, Metrics, -65),
    (Snr < 5.0) orelse (Loss > 0.35) orelse (Rssi < -92 andalso Loss > 0.15).

evaluate(LinkId, Metrics) ->
    ok = start(),
    case is_jammed(Metrics) of
        true ->
            Jammed = jammed_links(),
            case lists:member(LinkId, Jammed) of
                true -> ok;
                false -> ets:insert(?TAB, {jammed, [LinkId | Jammed]})
            end,
            {jammed, LinkId};
        false ->
            {clean, LinkId}
    end.

%% Evade jamming on LinkId by hopping to a clean channel and recording the link as jammed.
evade(LinkId) ->
    ok = start(),
    {jammed, _} = evaluate(LinkId, #{snr => 2.0, packet_loss => 0.6, rssi => -96}),
    OldChan = active_channel(),
    NewChan = next_clean_channel(OldChan),
    set_channel(NewChan),
    Count = case ets:lookup(?TAB, evasion_count) of
        [{evasion_count, C}] -> C + 1;
        [] -> 1
    end,
    ets:insert(?TAB, {evasion_count, Count}),
    {ok, #{old_channel => OldChan, new_channel => NewChan, avoided => LinkId, evasions => Count}}.

next_clean_channel(Old) ->
    Candidates = [1, 4, 7, 11, 15, 19, 23, 27, 31, 35],
    case [C || C <- Candidates, C =/= Old] of
        [Next | _] -> Next;
        [] -> 7
    end.

active_channel() ->
    ok = start(),
    case ets:lookup(?TAB, channel) of
        [{channel, C}] -> C;
        [] -> 7
    end.

set_channel(Chan) ->
    ok = start(),
    ets:insert(?TAB, {channel, Chan}),
    ok.

jammed_links() ->
    ok = start(),
    case ets:lookup(?TAB, jammed) of
        [{jammed, L}] -> L;
        [] -> []
    end.

clear_jam(LinkId) ->
    ok = start(),
    Jammed = [L || L <- jammed_links(), L =/= LinkId],
    ets:insert(?TAB, {jammed, Jammed}),
    ok.

status() ->
    ok = start(),
    Count = case ets:lookup(?TAB, evasion_count) of
        [{evasion_count, C}] -> C;
        [] -> 0
    end,
    #{
        active_channel => active_channel(),
        jammed_links => jammed_links(),
        evasion_count => Count
    }.
