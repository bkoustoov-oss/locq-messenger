%% locq_router.erl -- routing decision: shortest path (fewest hops),
%% tie-break by total signal stability (higher stability wins).
%% Edges are given as {From, To, Stability} with Stability > 0.
-module(locq_router).

-export([shortest_path/3, next_hop/2, cost/2]).

%% Edges: [{A, B, S}] (undirected for pathfinding).
shortest_path(Src, Dst, Edges) ->
    Graph = build_graph(Edges),
    Paths = dfs_paths(Src, Dst, Graph, [Src], sets:from_list([Src])),
    case Paths of
        [] ->
            {error, no_path};
        _ ->
            Best = best_of(Paths, Edges),
            {Best, cost(Best, Edges)}
    end.

%% next_hop(Path, Current) -> next node after Current in Path.
next_hop(Path, Current) ->
    case lists:dropwhile(fun(N) -> N =/= Current end, Path) of
        [_Current | Rest] -> hd(Rest)
    end.

%% Path cost: fewest hops first, then highest total stability.
cost(Path, Edges) ->
    {length(Path) - 1, -sum_stability(Path, Edges, 0.0)}.

sum_stability([_], _Edges, Acc) ->
    Acc;
sum_stability([A, B | Rest], Edges, Acc) ->
    sum_stability([B | Rest], Edges, Acc + edge_stab(A, B, Edges)).

edge_stab(A, B, Edges) ->
    lists:sum([S || {X, Y, S} <- Edges,
                     (X == A andalso Y == B) orelse (X == B andalso Y == A)]).

best_of([P], _Edges) ->
    P;
best_of([P | Rest], Edges) ->
    lists:foldl(fun(A, B) ->
        case cost(A, Edges) =< cost(B, Edges) of
            true -> A;
            false -> B
        end
    end, P, Rest).

%% Build adjacency graph: node => [{Neighbor, Stability}].
build_graph(Edges) ->
    lists:foldl(fun({A, B, S}, G) ->
        G1 = maps:update_with(A, fun(L) -> [{B, S} | L] end, [{B, S}], G),
        maps:update_with(B, fun(L) -> [{A, S} | L] end, [{A, S}], G1)
    end, #{}, Edges).

%% DFS over simple paths from Src to Dst.
%% Path is kept reversed (head = current node).
dfs_paths(Node, Dst, Graph, Path, Seen) ->
    case Node of
        Dst ->
            [lists:reverse(Path)];
        _ ->
            lists:flatmap(fun({N, _}) ->
                case sets:is_element(N, Seen) of
                    true -> [];
                    false -> dfs_paths(N, Dst, Graph, [N | Path], sets:add_element(N, Seen))
                end
            end, maps:get(Node, Graph, []))
    end.
