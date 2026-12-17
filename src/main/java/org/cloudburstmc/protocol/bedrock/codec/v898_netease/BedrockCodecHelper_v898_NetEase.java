package org.cloudburstmc.protocol.bedrock.codec.v898_netease;

import io.netty.buffer.ByteBuf;
import org.cloudburstmc.protocol.bedrock.codec.EntityDataTypeMap;
import org.cloudburstmc.protocol.bedrock.codec.netease.NeteaseAuthInputFlags;
import org.cloudburstmc.protocol.bedrock.codec.netease.NeteaseItemTranslator;
import org.cloudburstmc.protocol.bedrock.codec.v898.BedrockCodecHelper_v898;
import org.cloudburstmc.protocol.bedrock.data.Ability;
import org.cloudburstmc.protocol.bedrock.data.PlayerAuthInputData;
import org.cloudburstmc.protocol.bedrock.data.definitions.ItemDefinition;
import org.cloudburstmc.protocol.bedrock.data.inventory.ContainerSlotType;
import org.cloudburstmc.protocol.bedrock.data.inventory.ItemData;
import org.cloudburstmc.protocol.bedrock.data.inventory.descriptor.DefaultDescriptor;
import org.cloudburstmc.protocol.bedrock.data.inventory.descriptor.ItemDescriptor;
import org.cloudburstmc.protocol.bedrock.data.inventory.itemstack.request.TextProcessingEventOrigin;
import org.cloudburstmc.protocol.bedrock.data.inventory.itemstack.request.action.ItemStackRequestActionType;
import org.cloudburstmc.protocol.common.DefinitionRegistry;
import org.cloudburstmc.protocol.common.util.TypeMap;

import java.util.Set;

/**
 * Codec helper for NetEase protocol-898 clients.
 *
 * <ul>
 *   <li>PlayerAuthInput flags use the NetEase 860/898 wire layout ({@link NeteaseAuthInputFlags}).</li>
 *   <li>When a {@link NeteaseItemTranslator} is installed (one per session, see
 *       {@code nc.geyserext.netease.item.NeteaseItemRemap}), every item written goes out in the client's
 *       1.21.130 runtime-ID numbering and every item read is resolved back to Geyser's own definitions.
 *       All ItemData writes in this codec go through {@link #writeItem} or {@link #writeItemInstance}
 *       ({@code writeNetItem} delegates to {@code writeItem}), and recipe ingredients through
 *       {@link #writeItemDescriptor}; all reads go through {@link #getItemDefinitions()}.</li>
 * </ul>
 */
public class BedrockCodecHelper_v898_NetEase extends BedrockCodecHelper_v898 {

    private volatile NeteaseItemTranslator itemTranslator;
    /** The registry Geyser installed, before wrapping (re-wrapped if the translator is set afterwards). */
    private DefinitionRegistry<ItemDefinition> proxyItemDefinitions;

    public BedrockCodecHelper_v898_NetEase(EntityDataTypeMap entityData, TypeMap<Class<?>> gameRulesTypes,
                                           TypeMap<ItemStackRequestActionType> stackRequestActionTypes,
                                           TypeMap<ContainerSlotType> containerSlotTypes, TypeMap<Ability> abilities,
                                           TypeMap<TextProcessingEventOrigin> textProcessingEventOrigins) {
        super(entityData, gameRulesTypes, stackRequestActionTypes, containerSlotTypes, abilities, textProcessingEventOrigins);
    }

    public void setItemTranslator(NeteaseItemTranslator translator) {
        this.itemTranslator = translator;
        if (proxyItemDefinitions != null) {
            setItemDefinitions(proxyItemDefinitions);
        }
    }

    public NeteaseItemTranslator getItemTranslator() {
        return itemTranslator;
    }

    @Override
    public void setItemDefinitions(DefinitionRegistry<ItemDefinition> registry) {
        this.proxyItemDefinitions = registry;
        NeteaseItemTranslator translator = this.itemTranslator;
        super.setItemDefinitions(translator != null && registry != null ? translator.wrapInbound(registry) : registry);
    }

    @Override
    public void writeItem(ByteBuf buffer, ItemData item) {
        NeteaseItemTranslator translator = this.itemTranslator;
        super.writeItem(buffer, translator != null && item != null ? translator.toClient(item) : item);
    }

    @Override
    public void writeItemInstance(ByteBuf buffer, ItemData item) {
        NeteaseItemTranslator translator = this.itemTranslator;
        super.writeItemInstance(buffer, translator != null && item != null ? translator.toClient(item) : item);
    }

    @Override
    protected void writeItemDescriptor(ByteBuf buffer, ItemDescriptor descriptor) {
        NeteaseItemTranslator translator = this.itemTranslator;
        if (translator != null && descriptor instanceof DefaultDescriptor def && def.getItemId() != null
                && def.getItemId().getRuntimeId() != 0) {
            descriptor = new DefaultDescriptor(translator.toClient(def.getItemId()), def.getAuxValue());
        }
        super.writeItemDescriptor(buffer, descriptor);
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T extends Enum<?>> void readLargeVarIntFlags(ByteBuf buffer, Set<T> flags, Class<T> clazz) {
        if (clazz == PlayerAuthInputData.class) {
            NeteaseAuthInputFlags.read(buffer, (Set<PlayerAuthInputData>) flags);
            return;
        }
        super.readLargeVarIntFlags(buffer, flags, clazz);
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T extends Enum<?>> void writeLargeVarIntFlags(ByteBuf buffer, Set<T> flags, Class<T> clazz) {
        if (clazz == PlayerAuthInputData.class) {
            NeteaseAuthInputFlags.write(buffer, (Set<PlayerAuthInputData>) flags);
            return;
        }
        super.writeLargeVarIntFlags(buffer, flags, clazz);
    }
}
