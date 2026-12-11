%% locq_node.erl -- messenger node operations: send (RX/TX),
%% hold (store encrypted message), forward (deliver held messages),
%% local-field scanning, nearest-node selection, and jamming-aware routing.
-module(locq_node).

-export([start/0, local_id/0, set_local_id/1,
         send/3, send_with_info/3, forward_held/0, list_held/0,
         set_edges/1, add_edge/3, remove_edge/2, edges/0, active_edges/0,
         scan_local/1, nearest_node/1, last_scan/0,
         connect_peer/1, auto_connect_trusted/0, identify_device/2, advertise/1,
         push_inbox/1, inbox/0, burn_inbox/1]).

-define(TAB, locq_node_state).

start() ->
    _ = locq_store:start(),
    _ = locq_bt_sim:start(),
    _ = locq_jamdet:start(),
    _ = locq_voicecall:start(),
    _ = locq_vault:start(),
    _ = locq_audio:start(),
    _ = locq_dmc:start(),
    _ = locq_fm:start(),
    case ets:whereis(?TAB) of
        undefined ->
            ets:new(?TAB, [named_table, public, set]),
            ets:insert(?TAB, {local_id, <<"Local-Node">>}),
            ets:insert(?TAB, {edges, []}),
            ets:insert(?TAB, {inbox, []}),
            ets:insert(?TAB, {advertising, false}),
            ets:insert(?TAB, {last_scan, #{radius_m => 60.0, boosted => false, peers => []}}),
            ok;
        _ ->
            ok
    end.

local_id() ->
    ok = start(),
    [{local_id, Id}] = ets:lookup(?TAB, local_id),
    Id.

set_local_id(Id) when is_binary(Id), byte_size(Id) > 0 ->
    ok = start(),
    ets:insert(?TAB, {local_id, Id}),
    ok.

connect_peer(PeerId) ->
    ok = start(),
    case locq_bt:connect(PeerId) of
        {ok, Info} ->
            add_edge(local_id(), PeerId, maps:get(stability, Info, 9.0)),
            Peers = maps:get(peers, last_scan(), []),
            Name = case [maps:get(name, P, PeerId) || P <- Peers, maps:get(id, P) =:= PeerId] of
                [N | _] -> N;
                [] -> PeerId
            end,
            Kind = identify_device(Name, PeerId),
            _ = locq_vault:save_device(#{
                id => PeerId,
                name => Name,
                kind => Kind,
                auto_connect => true
            }),
            {ok, Info#{kind => Kind}};
        Err ->
            Err
    end.

identify_device(Name, Addr) ->
    L = string:lowercase(binary_to_list(<<Name/binary, " ", Addr/binary>>)),
    case contains_any(L, ["00:0a:9b", "00:19:01", "d4:36:39", "2c:dc:ad",
                          "00:08:7a", "00:1b:66", "88:1b:99", "e4:6f:13", "00:1c:d8",
                          "cardo", "packtalk", "freecom", "spirit", "sena",
                          "20s", "30k", "50s", "50r", "spider", "interphone", "lexin", "freedconn"]) of
        true -> <<"intercom_dmc">>;
        false ->
            case contains_any(L, ["locq", "oneplus", "pixel", "galaxy", "desktop", "laptop", "ubuntu", "pc"]) of
                true -> <<"locq_mesh">>;
                false -> <<"audio_headset">>
            end
    end.

contains_any(_Str, []) -> false;
contains_any(Str, [K | Rest]) ->
    case string:find(Str, K) of
        nomatch -> contains_any(Str, Rest);
        _ -> true
    end.

auto_connect_trusted() ->
    ok = start(),
    Trusted = locq_vault:auto_connect_list(),
    lists:filtermap(fun(D) ->
        Id = maps:get(id, D),
        case locq_bt:connect(Id) of
            {ok, _} ->
                add_edge(local_id(), Id, 9.0),
                {true, Id};
            _ ->
                false
        end
    end, Trusted).

advertise(Enable) ->
    ok = start(),
    ets:insert(?TAB, {advertising, Enable}),
    case locq_bt_port:available() of
        true -> locq_bt_port:advertise(Enable);
        false -> {ok, "ADVERTISE ok"}
    end.

push_inbox(Item) ->
    ok = start(),
    Cur = inbox(),
    ets:insert(?TAB, {inbox, [Item | Cur]}),
    ok.

inbox() ->
    ok = start(),
    case ets:lookup(?TAB, inbox) of
        [{inbox, L}] -> L;
        [] -> []
    end.

burn_inbox(MsgId) ->
    ok = start(),
    Filtered = [M || M <- inbox(), maps:get(id, M) =/= MsgId],
    ets:insert(?TAB, {inbox, Filtered}),
    ok.

%% Send a message from From to To (EUnit-compatible return: {delivered, Msg} | {held, Msg}).
send(From, To, Plain) ->
    case send_with_info(From, To, Plain) of
        {delivered, Msg, _Path} -> {delivered, Msg};
        {held, Msg} -> {held, Msg}
    end.

%% Send with routing path details for UI/API.
send_with_info(From, To, Plain) ->
    ok = start(),
    ok = locq_e2e:ensure_identity(From),
    ok = locq_e2e:ensure_identity(To),
    Id = msg_id(),
    AAD = Id,
    {CT, Tag, IV} = locq_e2e:seal(Plain, From, To, AAD),
    Msg = locq_msg:new(Id, From, To, CT),
    Msg2 = locq_msg:set_iv(Msg, IV),
    Msg3 = locq_msg:set_tag(Msg2, Tag),
    Msg4 = locq_msg:set_aad(Msg3, AAD),
    Edges = active_edges(),
    case locq_router:shortest_path(From, To, Edges) of
        {error, no_path} ->
            _ = locq_store:hold(Msg4),
            {held, Msg4};
        {Path, _Cost} ->
            Msg5 = locq_msg:set_hops(Msg4, max(0, length(Path) - 1)),
            {ok, _Plain, _Wiped} = deliver(Msg5),
            {delivered, locq_msg:set_status(Msg5, delivered), Path}
    end.

%% Forward all held messages whose recipient is now reachable.
forward_held() ->
    ok = start(),
    Held = locq_store:held(),
    Edges = active_edges(),
    lists:foreach(fun(M) ->
        case locq_router:shortest_path(locq_msg:from(M), locq_msg:to(M), Edges) of
            {error, no_path} ->
                ok;
            _ ->
                {ok, _Plain, _Wiped} = deliver(M),
                _ = locq_store:destroy(M)
        end
    end, Held).

list_held() ->
    ok = start(),
    locq_store:held().

set_edges(Edges) ->
    ok = start(),
    ets:insert(?TAB, {edges, Edges}),
    ok.

add_edge(A, B, Stability) ->
    ok = start(),
    Filtered = [E || {X, Y, _} = E <- edges(),
                     not ((X == A andalso Y == B) orelse (X == B andalso Y == A))],
    set_edges([{A, B, Stability} | Filtered]).

remove_edge(A, B) ->
    ok = start(),
    Filtered = [E || {X, Y, _} = E <- edges(),
                     not ((X == A andalso Y == B) orelse (X == B andalso Y == A))],
    set_edges(Filtered).

edges() ->
    ok = start(),
    case ets:lookup(?TAB, edges) of
        [{edges, E}] -> E;
        [] -> []
    end.

%% Filter out links currently flagged as jammed by locq_jamdet.
active_edges() ->
    Jammed = locq_jamdet:jammed_links(),
    [E || {A, B, _} = E <- edges(),
          not lists:member(link_key(A, B), Jammed),
          not lists:member(link_key(B, A), Jammed)].

link_key(A, B) ->
    <<A/binary, "->", B/binary>>.

%% Scan local section with configurable radius & increased-field boost.
%% Updates mesh edges from discovered peers and returns scan summary.
scan_local(Opts) ->
    ok = start(),
    {ok, RawPeers} = locq_bt:scan(Opts),
    Peers = [P#{kind => identify_device(maps:get(name, P, <<>>), maps:get(id, P, <<>>))} || P <- RawPeers],
    Self = local_id(),
    %% Auto-pair / auto-connect trusted devices & Cardo/Sena DMC units when boosted/auto enabled
    TrustedIds = [maps:get(id, D) || D <- locq_vault:auto_connect_list()],
    lists:foreach(fun(P) ->
        Pid = maps:get(id, P),
        Kind = maps:get(kind, P),
        ShouldAuto = lists:member(Pid, TrustedIds) orelse (Kind =:= <<"intercom_dmc">>),
        case ShouldAuto of
            true ->
                _ = locq_vault:save_device(#{id => Pid, name => maps:get(name, P, Pid), kind => Kind, auto_connect => true}),
                _ = locq_bt:connect(Pid);
            false ->
                ok
        end
    end, Peers),
    %% Build/refresh edges from Local-Node to discovered peers
    NewEdges = [{Self, maps:get(id, P), maps:get(stability, P, 1.0)} || P <- Peers],
    %% Also connect relay-capable peers to each other if in boosted/extended mode
    Boosted = maps:get(boosted, Opts, false),
    RelayEdges = case Boosted of
        true  -> relay_mesh_edges(Peers);
        false -> []
    end,
    set_edges(NewEdges ++ RelayEdges),
    Nearest = case Peers of
        [Best | _] -> Best;
        [] -> none
    end,
    ScanInfo = #{
        radius_m => maps:get(radius_m, Opts, 60.0),
        boosted => Boosted,
        peers => Peers,
        nearest => Nearest
    },
    ets:insert(?TAB, {last_scan, ScanInfo}),
    {ok, ScanInfo}.

relay_mesh_edges(Peers) ->
    Relays = [P || P <- Peers, lists:member(relay, maps:get(capabilities, P, []))],
    case Relays of
        [R1, R2 | Rest] ->
            All = [R1, R2 | Rest],
            [{maps:get(id, A), maps:get(id, B),
              min(maps:get(stability, A, 5.0), maps:get(stability, B, 5.0))}
             || {A, B} <- pairs(All)];
        _ ->
            []
    end.

pairs([A, B | Rest]) -> [{A, B} | pairs([B | Rest])];
pairs(_) -> [].

nearest_node(Opts) ->
    {ok, Peers} = locq_bt:scan(Opts),
    case Peers of
        [Best | _] -> {ok, Best};
        [] -> {error, no_peers}
    end.

last_scan() ->
    ok = start(),
    [{last_scan, Info}] = ets:lookup(?TAB, last_scan),
    Info.

deliver(Msg) ->
    %% Attempt over-the-air Bluetooth frame transmission if peer is connected;
    %% otherwise perform local simulation unseal/wipe.
    To = locq_msg:to(Msg),
    _ = locq_bt:send_frame(To, locq_wire:encode_msg(Msg, 5)),
    case locq_e2e:unseal(Msg) of
        {ok, Plain} ->
            Delivered = locq_msg:set_status(Msg, delivered),
            Wiped = locq_msg:wipe(Delivered),
            {ok, Plain, Wiped};
        {error, bad_aead} ->
            {error, bad_aead}
    end.

msg_id() ->
    list_to_binary(io_lib:format("m~b", [erlang:unique_integer([positive])])).
