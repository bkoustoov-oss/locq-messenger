%% locq_e2e.erl -- End-to-end encryption for LocQ messages.
%% Identities are ECDH x25519 keypairs generated per node.
%% The shared secret (per endpoint pair) is used to derive an
%% AES-256-GCM session key for each message (random IV/AAD).
-module(locq_e2e).

-export([ensure_identity/1, identity/1, pair_key/2,
         encrypt/3, decrypt/5, seal/4, unseal/1]).

%% Ensure a node identity exists (idempotent).
ensure_identity(Name) ->
    case persistent_term:get({e2e_identity, Name}, undefined) of
        undefined ->
            {Pub, Priv} = crypto:generate_key(ecdh, x25519),
            persistent_term:put({e2e_identity, Name}, {Pub, Priv}),
            ok;
        _ ->
            ok
    end.

identity(Name) ->
    persistent_term:get({e2e_identity, Name}, undefined).

%% Shared ECDH secret between two nodes (requires both identities).
pair_key(A, B) ->
    {_, PrivA} = identity(A),
    {PubB, _} = identity(B),
    crypto:compute_key(ecdh, PubB, PrivA, x25519).

%% Encrypt Plain with Key; returns {Ciphertext, Tag, IV}.
encrypt(Plain, Key, AAD) ->
    IV = crypto:strong_rand_bytes(12),
    {CT, Tag} = crypto:crypto_one_time_aead(aes_256_gcm, Key, IV, Plain, AAD, true),
    {CT, Tag, IV}.

%% Decrypt with Key; returns Plain or {error, bad_aead}.
decrypt(Key, IV, CT, Tag, AAD) ->
    case crypto:crypto_one_time_aead(aes_256_gcm, Key, IV, CT, AAD, Tag, false) of
        Plain when is_binary(Plain) -> {ok, Plain};
        _ -> {error, bad_aad}
    end.

%% Seal a plaintext for the message with id AAD (AAD identifies the message).
seal(Plain, From, To, AAD) ->
    ok = ensure_identity(From),
    ok = ensure_identity(To),
    Key = pair_key(From, To),
    encrypt(Plain, Key, AAD).

%% Unseal a message record's payload using the stored iv/tag/aad
%% and the endpoint-pair key derived from from/to.
unseal(Msg) ->
    From = locq_msg:from(Msg),
    To = locq_msg:to(Msg),
    ok = ensure_identity(From),
    ok = ensure_identity(To),
    Key = pair_key(From, To),
    decrypt(Key, locq_msg:iv(Msg), locq_msg:payload(Msg),
            locq_msg:tag(Msg), locq_msg:aad(Msg)).
