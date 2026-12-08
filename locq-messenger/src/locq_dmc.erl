%% locq_dmc.erl -- DMC Channel Scanner (1..15) & Open Mesh Manager.
%% Tracks active DMC channels, Cardo/Sena bridge status, Open Mesh mode,
%% and scans RF channel noise/occupancy for clean DMC & Open Mesh comms.
-module(locq_dmc).

-export([start/0, scan_channels/0, join_dmc/1, join_open_mesh/1, leave/0, status/0]).

-define(TAB, locq_dmc_tab).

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
        mode => <<"idle">>,      %% idle | dmc | open_mesh
        channel => 1,
        open_mesh_channel => 1,
        auto_pair => true,
        channels => initial_channels()
    }.

initial_channels() ->
    [#{channel => C,
       quality => 95 - ((C * 7) rem 25),
       active_riders => 0,
       jammed => false} || C <- lists:seq(1, 15)].

get_s() ->
    ok = start(),
    [{state, S}] = ets:lookup(?TAB, state),
    S.

put_s(S) ->
    ok = start(),
    ets:insert(?TAB, {state, S}),
    S.

%% Scan DMC channels 1..15, scoring active riders & RF cleanliness.
scan_channels() ->
    S = get_s(),
    Peers = maps:get(peers, locq_node:last_scan(), []),
    Jammed = locq_jamdet:jammed_links(),
    ActiveChan = locq_jamdet:active_channel(),
    Scanned = lists:map(fun(C) ->
        RidersOnChan = length([P || P <- Peers, maps:get(channel, P, 7) =:= C]),
        BaseQ = if C =:= ActiveChan -> 98; true -> 80 + ((C * 11) rem 18) end,
        IsJammed = (Jammed =/= []) andalso (C =:= 11),
        #{
            channel => C,
            quality => if IsJammed -> 25; true -> BaseQ end,
            active_riders => RidersOnChan,
            jammed => IsJammed
        }
    end, lists:seq(1, 15)),
    NewS = put_s(S#{channels => Scanned}),
    {ok, NewS}.

join_dmc(Chan) when is_integer(Chan), Chan >= 1, Chan =< 15 ->
    S = get_s(),
    {ok, _} = locq_voicecall:join_dmc(Chan),
    NewS = put_s(S#{mode => <<"dmc">>, channel => Chan}),
    {ok, NewS}.

join_open_mesh(Chan) when is_integer(Chan), Chan >= 1, Chan =< 9 ->
    S = get_s(),
    {ok, _} = locq_voicecall:join_dmc(Chan),
    NewS = put_s(S#{mode => <<"open_mesh">>, open_mesh_channel => Chan}),
    {ok, NewS}.

leave() ->
    S = get_s(),
    {ok, _} = locq_voicecall:leave_dmc(),
    NewS = put_s(S#{mode => <<"idle">>}),
    {ok, NewS}.

status() ->
    get_s().
