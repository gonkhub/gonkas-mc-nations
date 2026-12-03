package com.gonk.atlas.compat;

import java.util.List;
import java.util.Set;

import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import net.neoforged.fml.loading.LoadingModList;

// Applies a compat mixin only when the mod it targets is installed, so a pack without it never
// even tries.
public final class CompatPlugin implements IMixinConfigPlugin {
    @Override
    public void onLoad(String mixinPackage) {
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        final String mod;
        if (mixinClassName.endsWith("ChampionBoostMixin")) {
            mod = "mobchampions";
        } else if (mixinClassName.endsWith("TideHookMixin")) {
            mod = "tide";
        } else if (mixinClassName.endsWith("HullStrengthMixin")) {
            mod = "create_submarine";
        } else {
            mod = "create";
        }
        return LoadingModList.get() != null && LoadingModList.get().getModFileById(mod) != null;
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
    }

    @Override
    public List<String> getMixins() {
        return null;
    }

    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }
}
