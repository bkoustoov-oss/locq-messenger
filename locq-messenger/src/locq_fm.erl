%% locq_fm.erl -- Zero-internet hardware-only FM Radio tuner (V4L2 /dev/radio0,
%% RTL-SDR rtl_fm PCM demodulator, and paired Cardo/Sena BT FM bridge detection).
-module(locq_fm).

-export([start/0, status/0, hw_probe/0, scan_stations/0, tune/1, play/1,
         stop_radio/0, save_preset/2, share_fm/1, set_country/1]).

-define(TAB, locq_fm_tab).

start() ->
    case ets:whereis(?TAB) of
        undefined ->
            ets:new(?TAB, [named_table, public, set]),
            Probe = probe_hardware(),
            ets:insert(?TAB, {state, default_state(Probe)}),
            ok;
        _ ->
            ok
    end.

default_state(Probe) ->
    #{
        playing => false,
        sharing => false,
        frequency => 98.3,
        station_name => <<"98.3 MHz">>,
        country => <<"IN">>,
        hw_available => maps:get(hw_available, Probe, false),
        hw_mode => maps:get(hw_mode, Probe, <<"none">>),
        hw_detail => maps:get(hw_detail, Probe, <<"No hardware FM tuner attached">>),
        status_msg => maps:get(hw_detail, Probe, <<"No hardware FM tuner attached">>),
        stations => [],
        presets => default_presets(),
        port_pid => undefined
    }.

default_presets() ->
    [
        #{freq => 91.1, name => <<"Preset 1 (91.1 MHz)">>},
        #{freq => 93.5, name => <<"Preset 2 (93.5 MHz)">>},
        #{freq => 98.3, name => <<"Preset 3 (98.3 MHz)">>},
        #{freq => 100.1, name => <<"Preset 4 (100.1 MHz)">>},
        #{freq => 104.0, name => <<"Preset 5 (104.0 MHz)">>},
        #{freq => 106.4, name => <<"Preset 6 (106.4 MHz)">>}
    ].

get_s() ->
    ok = start(),
    [{state, S}] = ets:lookup(?TAB, state),
    S.

put_s(S) ->
    ok = start(),
    ets:insert(?TAB, {state, S}),
    S.

public_state(S) ->
    maps:remove(port_pid, S).

status() ->
    S = get_s(),
    Probe = probe_hardware(),
    public_state(S#{
        hw_available => maps:get(hw_available, Probe, false),
        hw_mode => maps:get(hw_mode, Probe, <<"none">>),
        hw_detail => maps:get(hw_detail, Probe, <<"No hardware FM tuner attached">>)
    }).

hw_probe() ->
    probe_hardware().

set_country(Code) ->
    S = get_s(),
    {ok, public_state(put_s(S#{country => Code}))}.

probe_hardware() ->
    case check_v4l2() of
        {ok, Dev} ->
            #{hw_available => true, hw_mode => <<"v4l2">>,
              hw_detail => <<"Hardware V4L2 FM tuner active on ", Dev/binary>>};
        none ->
            case check_rtlsdr() of
                {ok, RtlExe} ->
                    Detail = iolist_to_binary(["RTL-SDR USB FM receiver ready (", RtlExe, ")"]),
                    #{hw_available => true, hw_mode => <<"rtl_sdr">>, hw_detail => Detail};
                none ->
                    case check_bt_intercom() of
                        {ok, Name} ->
                            Detail = <<"No PC FM IC; paired ", Name/binary, " can play its built-in HW FM via BT Bridge">>,
                            #{hw_available => false, hw_mode => <<"bt_bridge">>, hw_detail => Detail};
                        none ->
                            #{hw_available => false, hw_mode => <<"none">>,
                              hw_detail => <<"No hardware FM receiver detected (requires RTL-SDR USB, Linux /dev/radio0, or Cardo/Sena HW FM).">>}
                    end
            end
    end.

check_v4l2() ->
    Helper = filename:join([priv_dir(), "locq_fm_linux"]),
    case os:type() of
        {unix, _} ->
            case filelib:is_regular(Helper) of
                true ->
                    Out = os:cmd("\"" ++ Helper ++ "\" probe"),
                    try locq_json:decode(list_to_binary(Out)) of
                        #{<<"v4l2">> := true, <<"device">> := Dev} -> {ok, Dev};
                        _ -> none
                    catch _:_ -> none
                    end;
                false ->
                    case filelib:is_file("/dev/radio0") of
                        true -> {ok, <<"/dev/radio0">>};
                        false -> none
                    end
            end;
        _ ->
            none
    end.

check_rtlsdr() ->
    Cand = case os:find_executable("rtl_fm") of
        false ->
            Local = filename:join([priv_dir(), "rtl_fm.exe"]),
            case filelib:is_regular(Local) of true -> Local; false -> false end;
        Path ->
            Path
    end,
    case Cand of
        false -> none;
        Exe ->
            %% Verify an actual USB RTL2832U dongle is attached via rtl_eeprom / rtl_test
            ProbeCmd = case os:find_executable("rtl_eeprom") of
                false -> "\"" ++ Exe ++ "\" -h";
                Eep -> "\"" ++ Eep ++ "\""
            end,
            Out = string:lowercase(os:cmd(ProbeCmd)),
            case {string:find(Out, "no supported devices"), string:find(Out, "usb_open error")} of
                {nomatch, nomatch} ->
                    case os:find_executable("rtl_eeprom") of
                        false -> none;
                        _ -> {ok, Exe}
                    end;
                _ ->
                    none
            end
    end.

check_bt_intercom() ->
    Scan = locq_node:last_scan(),
    Peers = maps:get(peers, Scan, []),
    Intercoms = [P || P <- Peers,
                      maps:get(kind, P, <<>>) =:= <<"intercom_dmc">> orelse
                      maps:get(category, P, <<>>) =:= <<"intercom_dmc">>],
    case Intercoms of
        [H | _] -> {ok, maps:get(name, H, maps:get(id, H, <<"Intercom">>))};
        [] -> none
    end.

priv_dir() ->
    case code:priv_dir(locq_messenger) of
        {error, _} -> "priv";
        Dir -> Dir
    end.

scan_stations() ->
    S = get_s(),
    Probe = probe_hardware(),
    Mode = maps:get(hw_mode, Probe, <<"none">>),
    {Stations, Msg} = case Mode of
        <<"v4l2">> ->
            scan_v4l2();
        <<"rtl_sdr">> ->
            scan_rtlsdr();
        _ ->
            {[], maps:get(hw_detail, Probe)}
    end,
    NewS = put_s(S#{
        hw_available => maps:get(hw_available, Probe, false),
        hw_mode => Mode,
        hw_detail => maps:get(hw_detail, Probe),
        stations => Stations,
        status_msg => Msg
    }),
    {ok, public_state(NewS)}.

scan_v4l2() ->
    Helper = filename:join([priv_dir(), "locq_fm_linux"]),
    Out = os:cmd("\"" ++ Helper ++ "\" scan"),
    try locq_json:decode(list_to_binary(Out)) of
        #{<<"ok">> := true, <<"stations">> := List} when is_list(List) ->
            Parsed = [#{
                freq => maps:get(<<"freq">>, X, 98.3),
                name => maps:get(<<"name">>, X, <<"HW FM">>)
            } || X <- List],
            Cnt = length(Parsed),
            Msg = iolist_to_binary(io_lib:format("V4L2 hardware scan complete: ~B stations", [Cnt])),
            {Parsed, Msg};
        _ ->
            {[], <<"V4L2 tuner scan returned no signals">>}
    catch _:_ ->
        {[], <<"V4L2 tuner scan error">>}
    end.

scan_rtlsdr() ->
    case os:find_executable("rtl_power") of
        false ->
            {[], <<"RTL-SDR ready; manual MHz tune enabled (install rtl_power for auto-seek)">>};
        RtlPwr ->
            Out = os:cmd("\"" ++ RtlPwr ++ "\" -f 87.5M:108.0M:200k -i 1 -1 -"),
            Parsed = parse_rtl_power(Out),
            Msg = iolist_to_binary(io_lib:format("RTL-SDR scan complete: ~B RF peaks", [length(Parsed)])),
            {Parsed, Msg}
    end.

parse_rtl_power(Text) ->
    Lines = string:tokens(Text, "\r\n"),
    lists:usort(lists:flatmap(fun(Line) ->
        Cols = [string:trim(C) || C <- string:tokens(Line, ",")],
        case length(Cols) >= 7 of
            true ->
                LowHz = safe_num(lists:nth(3, Cols)),
                StepHz = safe_num(lists:nth(5, Cols)),
                Bins = lists:nthtail(6, Cols),
                Vals = [safe_num(B) || B <- Bins],
                Avg = case Vals of [] -> -100.0; _ -> lists:sum(Vals) / length(Vals) end,
                Thresh = Avg + 8.0,
                lists:filtermap(fun({Idx, Db}) ->
                    case Db >= Thresh of
                        true ->
                            FreqMhz = (LowHz + ((Idx - 1) * StepHz)) / 1000000.0,
                            Rounded = round(FreqMhz * 10) / 10.0,
                            Label = iolist_to_binary(io_lib:format("FM ~.1f MHz (~.1f dB)", [Rounded, Db])),
                            {true, #{freq => Rounded, name => Label}};
                        false ->
                            false
                    end
                end, lists:zip(lists:seq(1, length(Vals)), Vals));
            false ->
                []
        end
    end, Lines)).

safe_num(Str) ->
    case string:to_float(Str) of
        {F, _} -> F;
        _ ->
            case string:to_integer(Str) of
                {I, _} -> float(I);
                _ -> -100.0
            end
    end.

tune(Freq) ->
    S0 = stop_active_port(get_s()),
    Probe = probe_hardware(),
    F = float(Freq),
    Stations = maps:get(stations, S0, []),
    StName = case [maps:get(name, St) || St <- Stations, abs(maps:get(freq, St, 0.0) - F) < 0.25] of
        [H | _] -> H;
        [] -> iolist_to_binary(io_lib:format("FM ~.1f MHz", [F]))
    end,
    Mode = maps:get(hw_mode, Probe, <<"none">>),
    case Mode of
        <<"v4l2">> ->
            Helper = filename:join([priv_dir(), "locq_fm_linux"]),
            _ = os:cmd(io_lib:format("\"~s\" tune ~.1f", [Helper, F])),
            NewS = put_s(S0#{
                frequency => F,
                station_name => StName,
                playing => true,
                hw_available => true,
                hw_mode => <<"v4l2">>,
                hw_detail => maps:get(hw_detail, Probe),
                status_msg => <<"Playing V4L2 hardware FM: ", StName/binary>>
            }),
            {ok, public_state(NewS)};
        <<"rtl_sdr">> ->
            {ok, RtlExe} = check_rtlsdr(),
            Pid = spawn_rtl_pcm_reader(RtlExe, F),
            NewS = put_s(S0#{
                frequency => F,
                station_name => StName,
                playing => true,
                hw_available => true,
                hw_mode => <<"rtl_sdr">>,
                hw_detail => maps:get(hw_detail, Probe),
                port_pid => Pid,
                status_msg => <<"Receiving live VHF FM via RTL-SDR: ", StName/binary>>
            }),
            {ok, public_state(NewS)};
        _ ->
            Detail = maps:get(hw_detail, Probe),
            NewS = put_s(S0#{
                frequency => F,
                station_name => StName,
                playing => false,
                hw_available => false,
                hw_mode => Mode,
                hw_detail => Detail,
                status_msg => Detail
            }),
            {ok, public_state(NewS)}
    end.

spawn_rtl_pcm_reader(RtlExe, FreqMhz) ->
    spawn(fun() ->
        FreqArg = lists:flatten(io_lib:format("~.1fM", [FreqMhz])),
        Port = open_port(
            {spawn_executable, RtlExe},
            [{args, ["-f", FreqArg, "-M", "wbfm", "-s", "200k", "-r", "16k", "-l", "0", "-"]},
             binary, stream, exit_status]
        ),
        rtl_pcm_loop(Port)
    end).

rtl_pcm_loop(Port) ->
    receive
        {Port, {data, Bin}} ->
            locq_voicecall:broadcast_ws_audio(Bin),
            rtl_pcm_loop(Port);
        stop ->
            catch port_close(Port),
            ok;
        {Port, {exit_status, _}} ->
            ok
    end.

stop_active_port(S) ->
    case maps:get(port_pid, S, undefined) of
        Pid when is_pid(Pid) -> Pid ! stop;
        _ -> ok
    end,
    case maps:get(hw_mode, S, <<"none">>) of
        <<"v4l2">> ->
            Helper = filename:join([priv_dir(), "locq_fm_linux"]),
            case filelib:is_regular(Helper) of
                true -> _ = os:cmd("\"" ++ Helper ++ "\" stop");
                false -> ok
            end;
        _ ->
            ok
    end,
    S#{port_pid => undefined}.

play(IdxOrFreq) when is_integer(IdxOrFreq) ->
    S = get_s(),
    Presets = maps:get(presets, S, []),
    case IdxOrFreq >= 1 andalso IdxOrFreq =< length(Presets) of
        true ->
            P = lists:nth(IdxOrFreq, Presets),
            tune(maps:get(freq, P));
        false ->
            tune(float(IdxOrFreq))
    end;
play(Freq) when is_float(Freq) ->
    tune(Freq).

stop_radio() ->
    S = stop_active_port(get_s()),
    {ok, public_state(put_s(S#{playing => false, sharing => false, status_msg => <<"FM hardware tuner stopped">>}))}.

save_preset(Slot, StationMap) when is_integer(Slot), Slot >= 1, Slot =< 6 ->
    S = get_s(),
    Presets = maps:get(presets, S, default_presets()),
    Updated = lists:map(fun({I, P}) ->
        case I =:= Slot of true -> StationMap; false -> P end
    end, lists:zip(lists:seq(1, length(Presets)), Presets)),
    {ok, public_state(put_s(S#{presets => Updated}))}.

share_fm(Share) when is_boolean(Share) ->
    S = get_s(),
    {ok, public_state(put_s(S#{sharing => Share}))}.
