%% locq_store.erl -- hold store for messages awaiting further
%% communication (hold-and-forward). Holds encrypted messages only.
-module(locq_store).

-export([start/0, hold/1, release/1, get/1, held/0, destroy/1]).

ensure_started() ->
    case ets:whereis(locq_store) of
        undefined -> start();
        _ -> ok
    end.

start() ->
    case ets:whereis(locq_store) of
        undefined ->
            ets:new(locq_store, [named_table, public, set]);
        _ ->
            ok
    end.

hold(Msg) ->
    ok = ensure_started(),
    Id = locq_msg:id(Msg),
    ets:insert(locq_store, {Id, Msg}),
    Msg.

release(Id) ->
    ets:delete(locq_store, Id).

get(Id) ->
    case ets:lookup(locq_store, Id) of
        [{Id, Msg}] -> Msg;
        [] -> undefined
    end.

held() ->
    lists:sort(fun(A, B) ->
        locq_msg:created(A) =< locq_msg:created(B)
    end, [Msg || {_, Msg} <- ets:tab2list(locq_store)]).

%% Self-destruct: remove the message from the store and wipe
%% all message data (plaintext and ciphertext material).
destroy(Msg) ->
    release(locq_msg:id(Msg)),
    locq_msg:wipe(Msg).

