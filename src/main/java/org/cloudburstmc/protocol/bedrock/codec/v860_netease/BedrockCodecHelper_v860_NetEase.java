package org.cloudburstmc.protocol.bedrock.codec.v860_netease;

import io.netty.buffer.ByteBuf;
import org.cloudburstmc.protocol.bedrock.codec.EntityDataTypeMap;
import org.cloudburstmc.protocol.bedrock.codec.v844.BedrockCodecHelper_v844;
import org.cloudburstmc.protocol.bedrock.data.Ability;
import org.cloudburstmc.protocol.bedrock.data.PlayerAuthInputData;
import org.cloudburstmc.protocol.bedrock.data.inventory.ContainerSlotType;
import org.cloudburstmc.protocol.bedrock.data.inventory.itemstack.request.TextProcessingEventOrigin;
import org.cloudburstmc.protocol.bedrock.data.inventory.itemstack.request.action.ItemStackRequestActionType;
import org.cloudburstmc.protocol.common.util.TypeMap;
import org.cloudburstmc.protocol.common.util.VarInts;

import java.math.BigInteger;
import java.util.Set;

public class BedrockCodecHelper_v860_NetEase extends BedrockCodecHelper_v844 {
    public BedrockCodecHelper_v860_NetEase(EntityDataTypeMap entityData, TypeMap<Class<?>> gameRulesTypes,
                                           TypeMap<ItemStackRequestActionType> stackRequestActionTypes,
                                           TypeMap<ContainerSlotType> containerSlotTypes, TypeMap<Ability> abilities,
                                           TypeMap<TextProcessingEventOrigin> textProcessingEventOrigins) {
        super(entityData, gameRulesTypes, stackRequestActionTypes, containerSlotTypes, abilities, textProcessingEventOrigins);
    }

    /** NetEase 860/898 PlayerAuthInput flag layout, ported from mc-dreamland/Geyser (see NeteaseAuthInputFlags). */
    @Override
    @SuppressWarnings("unchecked")
    public <T extends Enum<?>> void readLargeVarIntFlags(ByteBuf buffer, Set<T> flags, Class<T> clazz) {
        if (clazz == PlayerAuthInputData.class) {
            org.cloudburstmc.protocol.bedrock.codec.netease.NeteaseAuthInputFlags.read(buffer, (Set<PlayerAuthInputData>) flags);
            return;
        }
        super.readLargeVarIntFlags(buffer, flags, clazz);
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T extends Enum<?>> void writeLargeVarIntFlags(ByteBuf buffer, Set<T> flags, Class<T> clazz) {
        if (clazz == PlayerAuthInputData.class) {
            org.cloudburstmc.protocol.bedrock.codec.netease.NeteaseAuthInputFlags.write(buffer, (Set<PlayerAuthInputData>) flags);
            return;
        }
        super.writeLargeVarIntFlags(buffer, flags, clazz);
    }
}
