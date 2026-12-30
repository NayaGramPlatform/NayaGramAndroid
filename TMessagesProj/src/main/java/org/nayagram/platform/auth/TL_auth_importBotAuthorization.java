package org.nayagram.platform.auth;


import org.telegram.tlgen.*;
import org.telegram.tgnet.InputSerializedData;
import org.telegram.tgnet.OutputSerializedData;
import org.telegram.tgnet.TLMethod;

/**
 * auth.importBotAuthorization#67a3ff2c flags:# api_id:int api_hash:string bot_auth_token:string = auth.Authorization;
 * Telegram MTProto method allowing direct bot account authorization via bot token.
 */
public class TL_auth_importBotAuthorization extends TLMethod<TLGen_auth_Authorization> {
    public static final int constructor = 0x67a3ff2c;

    public int flags;
    public int api_id;
    public String api_hash;
    public String bot_auth_token;

    @Override
    public String getName() {
        return "auth.importBotAuthorization";
    }

    @Override
    public TLGen_auth_Authorization deserializeResponseT(InputSerializedData stream, int constructor, boolean exception) {
        if (constructor == 0xcd050916 || constructor == 0x2ea2c0d4 || constructor == 0x33fb7bb8) {
            TLGen_auth_Authorization_authorization auth = new TLGen_auth_Authorization_authorization();
            auth.readParams(stream, exception);
            return auth;
        }
        return TLGen_auth_Authorization.TLdeserialize(stream, constructor, exception);
    }

    @Override
    public void serializeToStream(OutputSerializedData stream) {
        stream.writeInt32(constructor);
        stream.writeInt32(flags);
        stream.writeInt32(api_id);
        stream.writeString(api_hash);
        stream.writeString(bot_auth_token);
    }

    @Override
    public String toString() {
        return "TL_auth_importBotAuthorization{" +
                "constructor=" + Integer.toHexString(constructor) +
                ", api_id=" + api_id +
                ", bot_auth_token=" + NGBotSessionManager.maskToken(bot_auth_token) +
                '}';
    }
}
