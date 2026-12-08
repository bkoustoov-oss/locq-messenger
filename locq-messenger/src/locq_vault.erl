%% locq_vault.erl -- Cryptographically signed & AES-256-GCM encrypted local
%% database for paired/trusted devices (Cardo, Sena, Earpiece, LocQ nodes).
%% Any tampering with the vault file or signature is detected on load.
-module(locq_vault).

-export([start/0, save_device/1, remove_device/1, get_device/1,
         trusted_devices/0, auto_connect_list/0, verify_vault/0,
         vault_path/0]).

-define(TAB, locq_vault_tab).
-define(VAULT_FILE, "priv/locq_vault.dat").
-define(KEY_FILE, "priv/locq_vault.key").

start() ->
    case ets:whereis(?TAB) of
        undefined ->
            ets:new(?TAB, [named_table, public, set]),
            ok = ensure_keys(),
            _ = load_vault(),
            ok;
        _ ->
            ok
    end.

vault_path() -> ?VAULT_FILE.

ensure_keys() ->
    filelib:ensure_dir(?KEY_FILE),
    case file:read_file(?KEY_FILE) of
        {ok, Bin} ->
            case safe_b2t(Bin) of
                {ok, #{enc_key := EK, ed_pub := Pub, ed_priv := Priv}} ->
                    ets:insert(?TAB, {keys, #{enc_key => EK, ed_pub => Pub, ed_priv => Priv}}),
                    ok;
                _ ->
                    generate_and_store_keys()
            end;
        {error, enoent} ->
            generate_and_store_keys()
    end.

generate_and_store_keys() ->
    EK = crypto:strong_rand_bytes(32),
    {Pub, Priv} = crypto:generate_key(eddsa, ed25519),
    Keys = #{enc_key => EK, ed_pub => Pub, ed_priv => Priv},
    ok = file:write_file(?KEY_FILE, term_to_binary(Keys)),
    ets:insert(?TAB, {keys, Keys}),
    ok.

vault_keys() ->
    [{keys, K}] = ets:lookup(?TAB, keys),
    K.

save_device(DeviceMap) ->
    ok = start(),
    Id = maps:get(id, DeviceMap),
    Entry = DeviceMap#{
        trusted => true,
        auto_connect => maps:get(auto_connect, DeviceMap, true),
        signed_at => os:system_time(second)
    },
    ets:insert(?TAB, {{dev, Id}, Entry}),
    ok = persist_vault(),
    {ok, Entry}.

remove_device(Id) ->
    ok = start(),
    ets:delete(?TAB, {dev, Id}),
    persist_vault().

get_device(Id) ->
    ok = start(),
    case ets:lookup(?TAB, {dev, Id}) of
        [{{dev, Id}, D}] -> {ok, D};
        [] -> undefined
    end.

trusted_devices() ->
    ok = start(),
    [D || {{dev, _}, D} <- ets:tab2list(?TAB)].

auto_connect_list() ->
    [D || D <- trusted_devices(), maps:get(auto_connect, D, true) =:= true].

persist_vault() ->
    #{enc_key := EK, ed_priv := Priv} = vault_keys(),
    Devices = trusted_devices(),
    Plain = term_to_binary(Devices),
    IV = crypto:strong_rand_bytes(12),
    AAD = <<"locq-vault-v1">>,
    {CT, Tag} = crypto:crypto_one_time_aead(aes_256_gcm, EK, IV, Plain, AAD, true),
    Envelope = <<IV/binary, Tag/binary, CT/binary>>,
    Sig = crypto:sign(eddsa, none, Envelope, [Priv, ed25519]),
    Payload = term_to_binary(#{v => 1, env => Envelope, sig => Sig}),
    filelib:ensure_dir(?VAULT_FILE),
    file:write_file(?VAULT_FILE, Payload).

load_vault() ->
    case file:read_file(?VAULT_FILE) of
        {error, enoent} ->
            ets:insert(?TAB, {integrity, clean}),
            ok;
        {ok, Bin} ->
            case verify_and_decrypt(Bin) of
                {ok, Devices} ->
                    lists:foreach(fun(D) ->
                        ets:insert(?TAB, {{dev, maps:get(id, D)}, D})
                    end, Devices),
                    ets:insert(?TAB, {integrity, clean}),
                    ok;
                {error, Reason} ->
                    ets:insert(?TAB, {integrity, {tampered, Reason}}),
                    {error, Reason}
            end
    end.

verify_vault() ->
    ok = start(),
    case file:read_file(?VAULT_FILE) of
        {error, enoent} -> {ok, clean};
        {ok, Bin} ->
            case verify_and_decrypt(Bin) of
                {ok, _} -> {ok, clean};
                {error, Reason} -> {error, {tampered, Reason}}
            end
    end.

verify_and_decrypt(Bin) ->
    #{enc_key := EK, ed_pub := Pub} = vault_keys(),
    case safe_b2t(Bin) of
        {ok, #{v := 1, env := <<IV:12/binary, Tag:16/binary, CT/binary>> = Env, sig := Sig}} ->
            case crypto:verify(eddsa, none, Env, Sig, [Pub, ed25519]) of
                true ->
                    case crypto:crypto_one_time_aead(aes_256_gcm, EK, IV, CT, <<"locq-vault-v1">>, Tag, false) of
                        Plain when is_binary(Plain) -> safe_b2t(Plain);
                        _ -> {error, bad_gcm_tag}
                    end;
                false ->
                    {error, bad_ed25519_sig}
            end;
        _ ->
            {error, corrupt_vault}
    end.

safe_b2t(Bin) ->
    try {ok, binary_to_term(Bin, [safe])}
    catch _:_ -> {error, invalid_term}
    end.
