%% locq_app.erl -- OTP application & standalone launcher for LocQ Messenger.
-module(locq_app).
-behaviour(application).

-export([start/0, start/2, stop/1]).

start() ->
    _ = application:ensure_all_started(crypto),
    ok = locq_node:start(),
    {ok, _} = locq_http:start(),
    ok.

start(_StartType, _StartArgs) ->
    start(),
    {ok, self()}.

stop(_State) ->
    locq_http:stop(),
    ok.
