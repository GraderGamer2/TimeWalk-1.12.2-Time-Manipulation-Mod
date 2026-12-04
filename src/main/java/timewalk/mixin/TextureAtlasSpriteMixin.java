package timewalk.mixin;

import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.texture.TextureUtil;
import net.minecraft.client.resources.data.AnimationMetadataSection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import timewalk.client.ClientTimeline;

@Mixin(TextureAtlasSprite.class)
abstract class TextureAtlasSpriteMixin {
    @Accessor("animationMetadata") abstract AnimationMetadataSection timewalk$animationMetadata();
    @Accessor("frameCounter") abstract int timewalk$getFrameCounter();
    @Accessor("frameCounter") abstract void timewalk$setFrameCounter(int frame);
    @Accessor("tickCounter") abstract int timewalk$getTickCounter();
    @Accessor("tickCounter") abstract void timewalk$setTickCounter(int tick);
    @Invoker("updateAnimationInterpolated") abstract void timewalk$interpolateAnimation();

    @Inject(method = "updateAnimation", at = @At("HEAD"), cancellable = true)
    private void timewalk$animateFire(CallbackInfo ci) {
        boolean rewind = ClientTimeline.rewinding();
        if (!rewind && !ClientTimeline.freezesFireAnimation()) {
            return;
        }
        TextureAtlasSprite sprite = (TextureAtlasSprite) (Object) this;
        String name = sprite.getIconName();
        if (!"minecraft:blocks/fire_layer_0".equals(name) && !"minecraft:blocks/fire_layer_1".equals(name)) {
            return;
        }
        ci.cancel();
        var metadata = timewalk$animationMetadata();
        if (!rewind || metadata == null) {
            return;
        }
        int tick = timewalk$getTickCounter();
        if (tick > 0) {
            timewalk$setTickCounter(tick - 1);
            if (metadata.isInterpolate()) {
                timewalk$interpolateAnimation();
            }
            return;
        }
        int count = metadata.getFrameCount() == 0 ? sprite.getFrameCount() : metadata.getFrameCount();
        if (count == 0) {
            return;
        }
        int frame = timewalk$getFrameCounter();
        int previousIndex = metadata.getFrameIndex(frame);
        frame = (frame + count - 1) % count;
        tick = metadata.getFrameTimeSingle(frame) - 1;
        timewalk$setFrameCounter(frame);
        timewalk$setTickCounter(tick);
        if (metadata.isInterpolate() && tick > 0) {
            timewalk$interpolateAnimation();
        } else {
            int index = metadata.getFrameIndex(frame);
            if (index != previousIndex && index >= 0 && index < sprite.getFrameCount()) {
                TextureUtil.uploadTextureMipmap(sprite.getFrameTextureData(index), sprite.getIconWidth(), sprite.getIconHeight(),
                    sprite.getOriginX(), sprite.getOriginY(), false, false);
            }
        }
    }
}
