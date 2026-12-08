%% locq_bt.erl -- Bluetooth transport behaviour and adapter dispatch.
%% Supports OS-specific adapters (Linux BlueZ, Windows WinRT/PnP) with
%% automatic fallback to the in-memory/local-field simulator (locq_bt_sim).
-module(locq_bt).

-export([adapter/0, set_adapter/1, scan/1, connect/1, send_frame/2, link_metrics/1]).

-callback scan(Opts :: map()) -> {ok, [map()]} | {error, term()}.
-callback connect(PeerId :: binary()) -> {ok, map()} | {error, term()}.
-callback send_frame(PeerId :: binary(), Payload :: binary()) -> ok | {error, term()}.
-callback link_metrics(PeerId :: binary()) -> {ok, map()} | {error, term()}.

set_adapter(Mod) when is_atom(Mod) ->
    persistent_term:put(locq_bt_adapter, Mod),
    ok.

adapter() ->
    case persistent_term:get(locq_bt_adapter, undefined) of
        undefined ->
            case os:type() of
                {win32, _} -> locq_bt_windows;
                {unix, _}  -> locq_bt_linux;
                _          -> locq_bt_sim
            end;
        Mod ->
            Mod
    end.

scan(Opts) ->
    (adapter()):scan(Opts).

connect(PeerId) ->
    (adapter()):connect(PeerId).

send_frame(PeerId, Payload) ->
    (adapter()):send_frame(PeerId, Payload).

link_metrics(PeerId) ->
    (adapter()):link_metrics(PeerId).
