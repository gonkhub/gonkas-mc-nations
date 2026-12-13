package com.thee.the_e.mixin;

import java.util.List;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import com.simibubi.create.content.kinetics.saw.TreeCutter;

import net.minecraft.core.BlockPos;

// The three lists a felled tree is made of, for TreeCutterClaimMixin.
@Mixin(value = TreeCutter.Tree.class, remap = false)
public interface TreeAccessor {

    @Accessor("logs")
    List<BlockPos> thee$logs();

    @Accessor("leaves")
    List<BlockPos> thee$leaves();

    @Accessor("attachments")
    List<BlockPos> thee$attachments();
}
