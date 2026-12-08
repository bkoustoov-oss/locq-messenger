%% locq_bt_windows.erl -- Real Windows Bluetooth adapter via locq_bt_port (priv/locq_bt_win.exe).
%% Falls back to locq_bt_sim only if LOCQ_SIM=1 or native port is unavailable.
-module(locq_bt_windows).
-behaviour(locq_bt).

-export([scan/1, connect/1, send_frame/2, link_metrics/1]).

use_sim() ->
    (os:getenv("LOCQ_SIM") =:= "1") orelse (not locq_bt_port:available()).

scan(Opts) ->
    case use_sim() of
        true -> locq_bt_sim:scan(Opts);
        false -> locq_bt_port:scan(Opts)
    end.

connect(PeerId) ->
    case use_sim() of
        true -> locq_bt_sim:connect(PeerId);
        false -> locq_bt_port:connect(PeerId)
    end.

send_frame(PeerId, Payload) ->
    case use_sim() of
        true -> locq_bt_sim:send_frame(PeerId, Payload);
        false -> locq_bt_port:send_frame(PeerId, Payload)
    end.

link_metrics(PeerId) ->
    case use_sim() of
        true -> locq_bt_sim:link_metrics(PeerId);
        false -> locq_bt_port:link_metrics(PeerId)
    end.
