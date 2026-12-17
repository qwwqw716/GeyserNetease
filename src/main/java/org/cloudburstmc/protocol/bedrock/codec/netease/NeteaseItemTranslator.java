/*
 * Copyright (c) 2026 EiluDick/ZDarkZ
 * Released under the MIT License.
 */

package org.cloudburstmc.protocol.bedrock.codec.netease;

import org.cloudburstmc.protocol.bedrock.data.definitions.ItemDefinition;
import org.cloudburstmc.protocol.bedrock.data.inventory.ItemData;
import org.cloudburstmc.protocol.common.DefinitionRegistry;

/**
 * Translates item runtime IDs between the palette the proxy (Geyser) uses and the palette the
 * NetEase client uses. Installed per session on a NetEase codec helper; the helper applies it in
 * every item write (ItemData, recipe descriptors) and wraps the item registry used for every read.
 *
 * <p>Kept free of Geyser types so the codec classes stay independent of Geyser internals.</p>
 */
public interface NeteaseItemTranslator {

    /** Returns the item as the client must see it (client runtime IDs, client block IDs). Never null for a non-null input. */
    ItemData toClient(ItemData item);

    /** Returns the client-side definition for a proxy-side definition. */
    ItemDefinition toClient(ItemDefinition definition);

    /** Wraps the proxy's item registry so that client runtime IDs resolve to the proxy's own definition objects. */
    DefinitionRegistry<ItemDefinition> wrapInbound(DefinitionRegistry<ItemDefinition> proxyRegistry);
}
