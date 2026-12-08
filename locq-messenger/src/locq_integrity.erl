%% locq_integrity.erl -- Cryptographic Ed25519 + SHA-256 signing & verification
%% of all LocQ BEAM modules and native executables (locq_bt_win.exe / locq_bt_linux).
%% Detects any binary tampering or unauthorized file modification on startup.
-module(locq_integrity).

-export([sign_executables/0, verify_all/0, status/0]).

-define(MANIFEST_FILE, "priv/locq_manifest.sig").
-define(SIGN_KEY_FILE, "priv/locq_sign.key").

sign_executables() ->
    {Pub, Priv} = ensure_sign_key(),
    Files = target_files(),
    Hashes = [{list_to_binary(F), sha256_file(F)} || F <- Files, filelib:is_file(F)],
    Body = term_to_binary(#{files => Hashes, signed_at => os:system_time(second)}),
    Sig = crypto:sign(eddsa, none, Body, [Priv, ed25519]),
    Manifest = term_to_binary(#{pub => Pub, body => Body, sig => Sig}),
    filelib:ensure_dir(?MANIFEST_FILE),
    ok = file:write_file(?MANIFEST_FILE, Manifest),
    {ok, length(Hashes)}.

verify_all() ->
    VaultStatus = locq_vault:verify_vault(),
    BinStatus = verify_manifest(),
    #{
        vault => format_status(VaultStatus),
        executables => format_status(BinStatus),
        tampered => (VaultStatus =/= {ok, clean}) orelse (BinStatus =/= {ok, clean})
    }.

status() ->
    verify_all().

verify_manifest() ->
    case file:read_file(?MANIFEST_FILE) of
        {error, enoent} ->
            {error, manifest_missing};
        {ok, Bin} ->
            try binary_to_term(Bin, [safe]) of
                #{pub := Pub, body := Body, sig := Sig} ->
                    case crypto:verify(eddsa, none, Body, Sig, [Pub, ed25519]) of
                        true ->
                            #{files := Hashes} = binary_to_term(Body, [safe]),
                            check_hashes(Hashes);
                        false ->
                            {error, bad_manifest_signature}
                    end;
                _ ->
                    {error, corrupt_manifest}
            catch _:_ ->
                {error, invalid_manifest}
            end
    end.

check_hashes([]) ->
    {ok, clean};
check_hashes([{FileBin, ExpectedHash} | Rest]) ->
    File = binary_to_list(FileBin),
    case filelib:is_file(File) of
        false -> {error, {missing_file, FileBin}};
        true ->
            case sha256_file(File) =:= ExpectedHash of
                true -> check_hashes(Rest);
                false -> {error, {tampered_file, FileBin}}
            end
    end.

ensure_sign_key() ->
    filelib:ensure_dir(?SIGN_KEY_FILE),
    case file:read_file(?SIGN_KEY_FILE) of
        {ok, Bin} ->
            try binary_to_term(Bin, [safe]) of
                {Pub, Priv} -> {Pub, Priv};
                _ -> gen_sign_key()
            catch _:_ -> gen_sign_key()
            end;
        _ ->
            gen_sign_key()
    end.

gen_sign_key() ->
    {Pub, Priv} = crypto:generate_key(eddsa, ed25519),
    ok = file:write_file(?SIGN_KEY_FILE, term_to_binary({Pub, Priv})),
    {Pub, Priv}.

target_files() ->
    Beams = filelib:wildcard("ebin/*.beam"),
    Native = [F || F <- ["priv/locq_bt_win.exe", "priv/locq_bt_linux"], filelib:is_file(F)],
    lists:sort(Beams ++ Native).

sha256_file(Path) ->
    {ok, Data} = file:read_file(Path),
    crypto:hash(sha256, Data).

format_status({ok, clean}) -> <<"verified">>;
format_status({error, Reason}) -> list_to_binary(io_lib:format("tampered:~p", [Reason])).
