%% locq_cli.erl -- simple command line interface for the LocQ core.
%% Commands are matched as strings (as passed by escript/erl argv).
-module(locq_cli).
-export([main/1]).

main(["send", From, To, Text]) ->
    _ = locq_store:start(),
    R = locq_node:send(From, To, Text),
    io:format("send -> ~p~n", [R]),
    halt(0);
main(["list"]) ->
    _ = locq_store:start(),
    io:format("held: ~p~n", [locq_node:list_held()]),
    halt(0);
main(["forward"]) ->
    _ = locq_store:start(),
    locq_node:forward_held(),
    io:format("after forward, held: ~p~n", [locq_node:list_held()]),
    halt(0);
main(["edges", A, B, S]) ->
    locq_node:set_edges([{A, B, S}]),
    io:format("edge set: ~p~n", [{A, B, S}]),
    halt(0);
main(["edges"]) ->
    io:format("edges: ~p~n", [locq_node:edges()]),
    halt(0);
main(["demo"]) ->
    _ = locq_store:start(),
    locq_node:set_edges([{<<"A">>, <<"B">>, 1.0}]),
    {held, _M} = locq_node:send(<<"A">>, <<"C">>, <<"msg1">>),
    io:format("held after send (A->C unreachable): ~p~n", [length(locq_node:list_held())]),
    locq_node:set_edges([{<<"A">>, <<"B">>, 1.0}, {<<"B">>, <<"C">>, 1.0}]),
    locq_node:forward_held(),
    io:format("held after forward (A->C reachable via B): ~p~n", [length(locq_node:list_held())]),
    halt(0);
main(_) ->
    io:format("usage: locq send <from> <to> <text> | list | forward | edges [A B S]~n"),
    halt(1).
