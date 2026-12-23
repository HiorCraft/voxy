package me.cortex.voxy.client.iris;

import me.cortex.voxy.client.core.IrisVoxyRenderPipeline;
import me.cortex.voxy.client.core.rendering.util.DepthFramebuffer;
import net.irisshaders.iris.backend.IrisImage;
import net.irisshaders.iris.gl.sampler.GlSampler;
import net.irisshaders.iris.gl.sampler.SamplerHolder;
import net.irisshaders.iris.gl.texture.TextureType;
import net.irisshaders.iris.pipeline.IrisRenderingPipeline;

import java.nio.ByteBuffer;
import java.util.function.Function;

public class VoxySamplers {
    public static void addSamplers(IrisRenderingPipeline pipeline, SamplerHolder samplers) {
        var patchData = ((IGetVoxyPatchData)pipeline).voxy$getPatchData();
        if (patchData != null) {
            addDepthSampler(pipeline, samplers, "vxDepthTexOpaque", pipe->pipe.fb);
            addDepthSampler(pipeline, samplers, "vxDepthTexTrans", pipe->pipe.fbTranslucent);
        }
    }

    private static void addDepthSampler(IrisRenderingPipeline pipeline, SamplerHolder samplers, String name, Function<IrisVoxyRenderPipeline, DepthFramebuffer> framebuffer) {
        var image = new VoxyDepthImage(pipeline, framebuffer);
        samplers.addTextureSampler(new SamplerHolder.TextureBinding(name, null, ()->GlSampler.MIPPED_NEAREST_NEAREST, null, ()->image), false, name);
    }

    //Voxys depth textures are raw gl textures, iris only accepts raw gl ids through IrisImage
    private record VoxyDepthImage(IrisRenderingPipeline pipeline, Function<IrisVoxyRenderPipeline, DepthFramebuffer> framebuffer) implements IrisImage {
        private me.cortex.voxy.client.core.gl.GlTexture texture() {
            var pipeData = ((IGetIrisVoxyPipelineData)this.pipeline).voxy$getPipelineData();
            if (pipeData == null || pipeData.thePipeline == null) {
                return null;
            }
            //In theory the first frame could be null
            return this.framebuffer.apply(pipeData.thePipeline).getDepthTex();
        }

        @Override
        public TextureType getType() {
            return TextureType.TEXTURE_2D;
        }

        @Override
        public int getWidth() {
            var texture = this.texture();
            return texture == null ? 1 : texture.getWidth();
        }

        @Override
        public int getHeight() {
            var texture = this.texture();
            return texture == null ? 1 : texture.getHeight();
        }

        @Override
        public int getDepth() {
            return 1;
        }

        @Override
        public long getView() {
            var texture = this.texture();
            return texture == null ? 0 : texture.id;
        }

        @Override
        public void upload(ByteBuffer data) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void clear() {
            throw new UnsupportedOperationException();
        }

        @Override
        public void close() {
            //Owned by the voxy pipeline
        }
    }
}
