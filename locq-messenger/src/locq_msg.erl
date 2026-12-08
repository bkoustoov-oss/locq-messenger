%% locq_msg.erl -- message record for the LocQ messenger.
%% A message is stored in encrypted (end-to-end) form only.
-module(locq_msg).

-export([new/4, id/1, from/1, to/1, payload/1, status/1, set_status/2, wipe/1, created/1,
         iv/1, set_iv/2, tag/1, set_tag/2, aad/1, set_aad/2,
         hops/1, set_hops/2, plaintext/1, set_plaintext/2,
         is_held/1, is_delivered/1, is_forwarded/1]).

-record(msg, {
    id       :: binary(),
    from     :: binary(),
    to       :: binary(),
    payload  :: binary(),   %% encrypted payload (ciphertext || tag)
    status   :: held | forwarded | delivered,
    created  :: integer(),
    hops     :: non_neg_integer(),
    iv       :: binary(),
    tag      :: binary(),
    aad      :: binary(),
    plaintext :: binary()   %% only transient, pre-encryption
}).

new(Id, From, To, Plain) ->
    #msg{id = Id, from = From, to = To, payload = Plain,
          status = held, created = os:system_time(),
          hops = 0, iv = <<>>, tag = <<>>, aad = <<>>, plaintext = undefined}.

id(R) -> element(2, R).
created(R) -> element(7, R).
from(R) -> element(3, R).
to(R) -> element(4, R).
payload(R) -> element(5, R).
status(R) -> element(6, R).
hops(R) -> element(8, R).
set_hops(R, N) -> R#msg{hops = N}.
iv(R) -> element(9, R).
set_iv(R, V) -> R#msg{iv = V}.
tag(R) -> element(10, R).
set_tag(R, V) -> R#msg{tag = V}.
aad(R) -> element(11, R).
set_aad(R, V) -> R#msg{aad = V}.
plaintext(R) -> element(12, R).
set_plaintext(R, P) -> R#msg{plaintext = P}.

set_status(R, S) -> R#msg{status = S}.

%% Wipe all message data (self-destruct).
wipe(R) ->
    R#msg{plaintext = undefined, payload = <<>>,
           iv = <<>>, tag = <<>>, aad = <<>>}.

is_held(R) -> element(6, R) =:= held.
is_delivered(R) -> element(6, R) =:= delivered.
is_forwarded(R) -> element(6, R) =:= forwarded.
