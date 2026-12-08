%% locq_wire.erl -- Binary wire protocol for LocQ over Bluetooth RFCOMM/mesh.
%% Frame format: <<"LQ", Version:8, Type:8, Payload/binary>>
%%   Type 1 = MSG   (E2E encrypted message)
%%   Type 2 = ACK   (delivery confirmation -> triggers self-destruct)
%%   Type 3 = VOICE (ephemeral DMC/private audio chunk)
%%   Type 4 = GOSSIP (neighbor link-stability table)
%%   Type 5 = MEDIA (shared music audio chunk)
%%   Type 6 = CALL  (shared call audio chunk)
-module(locq_wire).

-export([encode_msg/2, encode_ack/1, encode_voice/2, encode_media/2, encode_call_audio/2,
         decode/1, handle_incoming/2]).

-define(MAGIC, <<"LQ">>).
-define(VER, 1).
-define(TYPE_MSG, 1).
-define(TYPE_ACK, 2).
-define(TYPE_VOICE, 3).
-define(TYPE_GOSSIP, 4).
-define(TYPE_MEDIA, 5).
-define(TYPE_CALL, 6).

encode_msg(Msg, TTL) ->
    Id   = locq_msg:id(Msg),
    From = locq_msg:from(Msg),
    To   = locq_msg:to(Msg),
    Hops = locq_msg:hops(Msg),
    IV   = locq_msg:iv(Msg),
    Tag  = locq_msg:tag(Msg),
    AAD  = locq_msg:aad(Msg),
    CT   = locq_msg:payload(Msg),
    Body = term_to_binary({Id, From, To, TTL, Hops, IV, Tag, AAD, CT}),
    <<?MAGIC/binary, ?VER:8, ?TYPE_MSG:8, Body/binary>>.

encode_ack(MsgId) ->
    <<?MAGIC/binary, ?VER:8, ?TYPE_ACK:8, MsgId/binary>>.

encode_voice(Channel, AudioBin) ->
    <<?MAGIC/binary, ?VER:8, ?TYPE_VOICE:8, Channel:8, AudioBin/binary>>.

encode_media(Channel, AudioBin) ->
    <<?MAGIC/binary, ?VER:8, ?TYPE_MEDIA:8, Channel:8, AudioBin/binary>>.

encode_call_audio(Channel, AudioBin) ->
    <<?MAGIC/binary, ?VER:8, ?TYPE_CALL:8, Channel:8, AudioBin/binary>>.

decode(<<"LQ", ?VER:8, ?TYPE_MSG:8, Body/binary>>) ->
    case safe_b2t(Body) of
        {ok, {Id, From, To, TTL, Hops, IV, Tag, AAD, CT}} ->
            {ok, #{type => msg, id => Id, from => From, to => To,
                   ttl => TTL, hops => Hops, iv => IV, tag => Tag, aad => AAD, ct => CT}};
        _ ->
            {error, invalid_frame}
    end;
decode(<<"LQ", ?VER:8, ?TYPE_ACK:8, MsgId/binary>>) ->
    {ok, #{type => ack, id => MsgId}};
decode(<<"LQ", ?VER:8, ?TYPE_VOICE:8, Channel:8, AudioBin/binary>>) ->
    {ok, #{type => voice, channel => Channel, audio => AudioBin}};
decode(<<"LQ", ?VER:8, ?TYPE_MEDIA:8, Channel:8, AudioBin/binary>>) ->
    {ok, #{type => media, channel => Channel, audio => AudioBin}};
decode(<<"LQ", ?VER:8, ?TYPE_CALL:8, Channel:8, AudioBin/binary>>) ->
    {ok, #{type => call_audio, channel => Channel, audio => AudioBin}};
decode(_) ->
    {error, invalid_frame}.

safe_b2t(Bin) ->
    try {ok, binary_to_term(Bin, [safe])}
    catch _:_ -> error
    end.

handle_incoming(PeerAddr, FrameBin) ->
    case decode(FrameBin) of
        {ok, #{type := msg, id := Id, from := From, to := To, ttl := TTL, hops := Hops,
               iv := IV, tag := Tag, aad := AAD, ct := CT}} ->
            Msg = locq_msg:set_hops(
                    locq_msg:set_aad(
                      locq_msg:set_tag(
                        locq_msg:set_iv(
                          locq_msg:new(Id, From, To, CT), IV), Tag), AAD), Hops),
            Self = locq_node:local_id(),
            case To =:= Self of
                true ->
                    case locq_e2e:unseal(Msg) of
                        {ok, Plain} ->
                            locq_node:push_inbox(#{
                                id => Id, from => From, to => To,
                                text => Plain, hops => Hops,
                                received_at => os:system_time(millisecond)
                            }),
                            _ = locq_bt:send_frame(PeerAddr, encode_ack(Id)),
                            _ = locq_msg:wipe(Msg),
                            ok;
                        {error, _} ->
                            ok
                    end;
                false when TTL > 0 ->
                    %% Relay or hold encrypted
                    _ = locq_store:hold(Msg),
                    locq_node:forward_held(),
                    ok;
                false ->
                    ok
            end;
        {ok, #{type := ack, id := MsgId}} ->
            case locq_store:get(MsgId) of
                undefined -> ok;
                M -> _ = locq_store:destroy(M), ok
            end;
        {ok, #{type := voice, channel := Chan, audio := Audio}} ->
            locq_voicecall:on_rx_audio(PeerAddr, Chan, Audio);
        {ok, #{type := media, channel := Chan, audio := Audio}} ->
            locq_voicecall:on_rx_audio(PeerAddr, Chan, Audio);
        {ok, #{type := call_audio, channel := Chan, audio := Audio}} ->
            locq_voicecall:on_rx_audio(PeerAddr, Chan, Audio);
        {error, _} ->
            ok
    end.
