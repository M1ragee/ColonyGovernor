package com.mirage.colonygovernor.core;

import com.google.common.reflect.TypeToken;
import com.minecolonies.api.colony.requestsystem.factory.IFactoryController;
import com.minecolonies.api.colony.requestsystem.location.ILocation;
import com.minecolonies.api.colony.requestsystem.resolver.IRequestResolverFactory;
import com.minecolonies.api.colony.requestsystem.token.IToken;
import com.minecolonies.api.util.constant.TypeConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;

/**
 * Factory enregistree aupres de StandardFactoryController pour persister et synchroniser
 * GovernorRequestResolver entre sauvegarde monde, serveur et client (v1.6.2).
 */
public final class GovernorRequestResolverFactory implements IRequestResolverFactory<GovernorRequestResolver> {

    private static final String NBT_TOKEN = "Token";
    private static final String NBT_LOCATION = "Location";
    private static final short SERIALIZATION_ID = 28641;

    @Override
    public TypeToken<? extends GovernorRequestResolver> getFactoryOutputType() {
        return TypeToken.of(GovernorRequestResolver.class);
    }

    @Override
    public TypeToken<? extends ILocation> getFactoryInputType() {
        return TypeConstants.ILOCATION;
    }

    @Override
    public GovernorRequestResolver getNewInstance(IFactoryController factoryController, ILocation location, Object... context)
            throws IllegalArgumentException {
        IToken<?> token = GovernorRequestResolver.createToken(factoryController);
        return new GovernorRequestResolver(location, token);
    }

    @Override
    public CompoundTag serialize(IFactoryController controller, GovernorRequestResolver resolver) {
        CompoundTag tag = new CompoundTag();
        tag.put(NBT_TOKEN, controller.serialize(resolver.getId()));
        tag.put(NBT_LOCATION, controller.serialize(resolver.getLocation()));
        return tag;
    }

    @Override
    public GovernorRequestResolver deserialize(IFactoryController controller, CompoundTag nbt) {
        IToken<?> token = controller.deserialize(nbt.getCompound(NBT_TOKEN));
        ILocation location = controller.deserialize(nbt.getCompound(NBT_LOCATION));
        GovernorRequestResolver resolver = new GovernorRequestResolver(location, token);
        GovernorRequestResolver.rememberDeserialized(resolver);
        return resolver;
    }

    @Override
    public void serialize(IFactoryController controller, GovernorRequestResolver resolver, FriendlyByteBuf buffer) {
        controller.serialize(buffer, resolver.getId());
        controller.serialize(buffer, resolver.getLocation());
    }

    @Override
    public GovernorRequestResolver deserialize(IFactoryController controller, FriendlyByteBuf buffer) {
        IToken<?> token = controller.deserialize(buffer);
        ILocation location = controller.deserialize(buffer);
        return new GovernorRequestResolver(location, token);
    }

    @Override
    public short getSerializationId() {
        return SERIALIZATION_ID;
    }
}
