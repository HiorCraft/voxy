package me.cortex.voxy.client.iris;

import com.google.common.collect.ImmutableSet;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.opengl.GlBuffer;
import com.mojang.renderpearl.backend.opengl.GlTextureView;
import it.unimi.dsi.fastutil.ints.Int2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectFunction;
import kroppeb.stareval.function.FunctionReturn;
import kroppeb.stareval.function.Type;
import me.cortex.voxy.client.core.IrisVoxyRenderPipeline;
import me.cortex.voxy.client.core.rendering.util.LightMapHelper;
import me.cortex.voxy.client.mixin.iris.IrisRenderingPipelineAccessor;
import me.cortex.voxy.common.Logger;
import net.irisshaders.iris.backend.IrisImage;
import net.irisshaders.iris.gl.buffer.ShaderStorageBufferHolder;
import net.irisshaders.iris.gl.image.ImageHolder;
import net.irisshaders.iris.gl.sampler.GlSampler;
import net.irisshaders.iris.gl.sampler.SamplerHolder;
import net.irisshaders.iris.gl.texture.InternalTextureFormat;
import net.irisshaders.iris.gl.uniform.UniformType;
import net.irisshaders.iris.layer.GbufferPrograms;
import net.irisshaders.iris.opengl.GlRenderBackend;
import net.irisshaders.iris.pipeline.IrisRenderingPipeline;
import net.irisshaders.iris.targets.RenderTarget;
import net.irisshaders.iris.targets.RenderTargets;
import net.irisshaders.iris.targets.WorldRenderTargets;
import net.irisshaders.iris.uniforms.CapturedRenderingState;
import net.irisshaders.iris.uniforms.custom.CustomUniforms;
import net.irisshaders.iris.uniforms.custom.cached.*;
import org.joml.*;
import org.lwjgl.system.MemoryUtil;

import java.lang.Math;
import java.util.*;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;
import java.util.function.LongConsumer;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import static org.lwjgl.opengl.ARBDirectStateAccess.glBindTextureUnit;
import static org.lwjgl.opengl.GL30C.glBindBufferRange;
import static org.lwjgl.opengl.GL33C.glBindSampler;
import static org.lwjgl.opengl.GL43C.GL_SHADER_STORAGE_BUFFER;

public class IrisVoxyRenderPipelineData {
    public IrisVoxyRenderPipeline thePipeline;
    public final List<Supplier<GpuTextureView>> opaqueDrawTargets;
    public final List<Supplier<GpuTextureView>> translucentDrawTargets;
    private final String opaquePatch;
    private final String translucentPatch;
    private final StructLayout uniforms;
    private final Runnable blendingSetup;
    private final ImageSet imageSet;
    private final SSBOSet ssboSet;
    public final boolean renderToVanillaDepth;
    public final float[] resolutionScale;
    public final String TAA;
    public final boolean useViewportDims;
    public final boolean deferTranslucency;
    public final boolean skipShaderDepthHackFix;
    public final boolean useDynamicFarPlane;

    private IrisVoxyRenderPipelineData(IrisShaderPatch patch, List<Supplier<GpuTextureView>> opaqueDrawTargets, List<Supplier<GpuTextureView>> translucentDrawTargets, StructLayout uniformSet, Runnable blendingSetup, ImageSet imageSet, SSBOSet ssboSet) {
        this.opaqueDrawTargets = opaqueDrawTargets;
        this.translucentDrawTargets = translucentDrawTargets;
        this.opaquePatch = patch.getPatchOpaqueSource();
        this.translucentPatch = patch.getPatchTranslucentSource();
        this.uniforms = uniformSet;
        this.blendingSetup = blendingSetup;
        this.imageSet = imageSet;
        this.ssboSet = ssboSet;
        this.renderToVanillaDepth = patch.emitToVanillaDepth();
        this.TAA = patch.getTAAShift();
        this.resolutionScale = patch.getRenderScale();
        this.useViewportDims = patch.useViewportDims();
        this.deferTranslucency = patch.deferedTranslucentRendering();
        this.skipShaderDepthHackFix = patch.skipShaderDepthHackFix();
        this.useDynamicFarPlane = patch.useDynamicFarPlane();
    }

    public SSBOSet getSsboSet() {
        return this.ssboSet;
    }

    public ImageSet getImageSet() {
        return this.imageSet;
    }

    public StructLayout getUniforms() {
        return this.uniforms;
    }
    public Runnable getBlender() {
        return this.blendingSetup;
    }
    public String opaqueFragPatch() {
        return this.opaquePatch;
    }
    public String translucentFragPatch() {
        return this.translucentPatch;
    }


    public static IrisVoxyRenderPipelineData buildPipeline(IrisRenderingPipeline ipipe, IrisShaderPatch patch, CustomUniforms cu, ShaderStorageBufferHolder ssboHolder) {
        var uniforms = createUniformLayoutStructAndUpdater(createUniformSet(cu, patch));


        var imageSet = createImageSet(ipipe, patch);

        var ssboSet = createSSBOLayouts(patch.getSSBOs(), ssboHolder);

        var opaqueDrawTargets = getDrawBuffers(patch.getOpqaueTargets(), ipipe.getFlippedAfterPrepare(), ((IrisRenderingPipelineAccessor)ipipe).getRenderTargets());
        var translucentDrawTargets = getDrawBuffers(patch.getTranslucentTargets(), ipipe.getFlippedAfterPrepare(), ((IrisRenderingPipelineAccessor)ipipe).getRenderTargets());



        //TODO: need to transform the string patch with the uniform decleration aswell as sampler declerations
        return new IrisVoxyRenderPipelineData(patch, opaqueDrawTargets, translucentDrawTargets, uniforms, patch.createBlendSetup(), imageSet, ssboSet);
    }

    //Iris recreates the textures (and views) of its render targets on resize, so they must be queried every frame
    private static List<Supplier<GpuTextureView>> getDrawBuffers(int[] targets, ImmutableSet<Integer> stageWritesToAlt, RenderTargets rt) {
        List<Supplier<GpuTextureView>> targetTextures = new ArrayList<>(targets.length);
        for (int index : targets) {
            RenderTarget target = rt.getOrCreate(index);
            boolean alt = stageWritesToAlt.contains(index);
            targetTextures.add(()->target.getTextureView(alt, false));
        }
        return targetTextures;
    }


    private static String convertToGlslType(UniformType type) {
        return switch (type) {
            case INT -> "int";
            case FLOAT -> "float";
            case MAT3 -> "mat3";
            case MAT4 -> "mat4";
            case VEC2 -> "vec2";
            case VEC2I -> "ivec2";
            case VEC3 -> "vec3";
            case VEC3I -> "ivec3";
            case VEC4 -> "vec4";
            case VEC4I -> "ivec4";
        };
    }

    public boolean shouldDeferTranslucency() {
        return false;
    }

    public record StructLayout(int size, String layout, LongConsumer updater) {}
    private static StructLayout createUniformLayoutStructAndUpdater(List<UniformWritingHolder> uniforms) {
        if (uniforms.size() == 0) {
            return null;
        }

        List<UniformWritingHolder>[] ordering = new List[]{new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>()};

        //Creates an optimial struct layout for the uniforms
        for (var uniform : uniforms) {
            int order = getUniformOrdering(uniform.type);
            ordering[order].add(uniform);
        }

        //Emit the ordering, note this is not optimial, but good enough, e.g. if have even number of align 2, emit that after align 4
        int pos = 0;
        Int2ObjectLinkedOpenHashMap<UniformWritingHolder> layout = new Int2ObjectLinkedOpenHashMap<>();
        for (var uniform : ordering[0]) {//Emit exact align 4
            layout.put(pos, uniform); pos += getSizeAndAlignment(uniform.type)>>5;
        }
        if (!ordering[1].isEmpty() && (ordering[1].size()&1)==0) {
            //Emit all the align 2 as there is an even number of them
            for (var uniform : ordering[1]) {
                layout.put(pos, uniform); pos += getSizeAndAlignment(uniform.type)>>5;
            }
            ordering[1].clear();
        }
        //Emit align 3
        for (var uniform : ordering[2]) {//Emit size odd, alignment must be 4
            layout.put(pos, uniform); pos += getSizeAndAlignment(uniform.type)>>5;
            //We must get a size 1 to pad to align 4
            if (!ordering[3].isEmpty()) {//Size 1
                uniform = ordering[3].removeFirst();
                layout.put(pos, uniform); pos += getSizeAndAlignment(uniform.type)>>5;
            } else {//Padding must be injected
                pos += 1;
            }
        }

        //Emit align 2
        for (var uniform : ordering[1]) {
            layout.put(pos, uniform); pos += getSizeAndAlignment(uniform.type)>>5;
        }

        //Emit align 1
        for (var uniform : ordering[3]) {
            layout.put(pos, uniform); pos += getSizeAndAlignment(uniform.type)>>5;
        }

        if (layout.size()!=uniforms.size()) {
            throw new IllegalStateException();
        }

        //We have our ordering and aligned offsets, generate an updater aswell as the layout

        String structLayout;
        {
            StringBuilder struct = new StringBuilder("{\n");
            for (var pair : layout.int2ObjectEntrySet()) {
                struct.append("\t").append(convertToGlslType(pair.getValue().type)).append(" ").append(pair.getValue().name).append(";\n");
            }
            struct.append("}");
            structLayout = struct.toString();
        }

        LongConsumer updater;
        {
            LongConsumer[] updaters = new LongConsumer[uniforms.size()];
            int i = 0;
            for (var pair : layout.int2ObjectEntrySet()) {
                updaters[i++] = pair.getValue().writingFactory.get(pair.getIntKey()*4L);
            }

            updater = ptr -> {
                for (var u : updaters) {
                    u.accept(ptr);
                }
            };//Writes all the uniforms to the locations
        }
        return new StructLayout(pos*4, structLayout, updater);//*4 since each slot is 4 bytes
    }

    private static LongConsumer createWriter(long offset, FunctionReturn ret, CachedUniform uniform) {
        if (uniform instanceof BooleanCachedUniform bcu) {
            return ptr->{ptr += offset;
                bcu.writeTo(ret);
                MemoryUtil.memPutInt(ptr, ret.booleanReturn?1:0);
            };
        } else if (uniform instanceof FloatCachedUniform fcu) {
            return ptr->{ptr += offset;
                fcu.writeTo(ret);
                MemoryUtil.memPutFloat(ptr, ret.floatReturn);
            };
        } else if (uniform instanceof IntCachedUniform icu) {
            return ptr->{ptr += offset;
                icu.writeTo(ret);
                MemoryUtil.memPutInt(ptr, ret.intReturn);
            };
        } else if (uniform instanceof Float2VectorCachedUniform v2fcu) {
            return ptr->{ptr += offset;
                v2fcu.writeTo(ret);
                ((Vector2f)ret.objectReturn).getToAddress(ptr);
            };
        } else if (uniform instanceof Float3VectorCachedUniform v3fcu) {
            return ptr->{ptr += offset;
                v3fcu.writeTo(ret);
                ((Vector3f)ret.objectReturn).getToAddress(ptr);
            };
        } else if (uniform instanceof Float4VectorCachedUniform v4fcu) {
            return ptr->{ptr += offset;
                v4fcu.writeTo(ret);
                ((Vector4f)ret.objectReturn).getToAddress(ptr);
            };
        } else if (uniform instanceof Int2VectorCachedUniform v2icu) {
            return ptr->{ptr += offset;
                v2icu.writeTo(ret);
                ((Vector2i)ret.objectReturn).getToAddress(ptr);
            };
        } else if (uniform instanceof Int3VectorCachedUniform v3icu) {
            return ptr->{ptr += offset;
                v3icu.writeTo(ret);
                ((Vector3i)ret.objectReturn).getToAddress(ptr);
            };
        } else if (uniform instanceof Float4MatrixCachedUniform f4mcu) {
            return ptr->{ptr += offset;
                f4mcu.writeTo(ret);
                ((Matrix4f)ret.objectReturn).getToAddress(ptr);
            };
        } else {
            throw new IllegalStateException("Unknown uniform type " + uniform.getClass().getName());
        }
    }


    private static int P(int size, int align) {
        return size<<5|align;
    }
    private static int getSizeAndAlignment(UniformType type) {
        return switch (type) {
            case INT, FLOAT -> P(1,1);//Size, Alignment
            case MAT3 -> P(4+4+3,4);//is funky as each row is a vec3 padded to a vec4
            case MAT4 -> P(4*4,4);
            case VEC2, VEC2I -> P(2,2);
            case VEC3, VEC3I -> P(3,4);
            case VEC4, VEC4I -> P(4,4);
        };
    }
    private static int getUniformOrdering(UniformType type) {
        return switch (type) {
            case MAT4, VEC4, VEC4I -> 0;
            case VEC2, VEC2I -> 1;
            case VEC3, VEC3I, MAT3 -> 2;
            case INT, FLOAT -> 3;
        };
    }

    private record UniformWritingHolder(String name, UniformType type, Long2ObjectFunction<LongConsumer> writingFactory) {

    }
    private static List<UniformWritingHolder> createUniformSet(CustomUniforms cu, IrisShaderPatch patch) {
        Set<String> requested = new LinkedHashSet<>(List.of(patch.getUniformList()));
        List<UniformWritingHolder> uniforms = new ArrayList<>();

        FunctionReturn cachedReturn = new FunctionReturn();
        for (var uniform : cu.frameUniforms()) {
            if (requested.remove(uniform.getName())) {
                uniforms.add(new UniformWritingHolder(uniform.getName(), Type.convert(uniform.getType()), offset->createWriter(offset, cachedReturn, uniform)));
            }
        }

        //Iris evaluates these per draw, so they are not part of the frame uniforms
        addDrawUniform(uniforms, requested, "entityId", UniformType.INT, ptr->MemoryUtil.memPutInt(ptr, CapturedRenderingState.INSTANCE.getCurrentRenderedEntity()));
        addDrawUniform(uniforms, requested, "renderStage", UniformType.INT, ptr->MemoryUtil.memPutInt(ptr, GbufferPrograms.getCurrentPhase().ordinal()));
        addDrawUniform(uniforms, requested, "iris_currentAlphaTest", UniformType.FLOAT, ptr->MemoryUtil.memPutFloat(ptr, CapturedRenderingState.INSTANCE.getCurrentAlphaTest()));
        addDrawUniform(uniforms, requested, "alphaTestRef", UniformType.FLOAT, ptr->MemoryUtil.memPutFloat(ptr, CapturedRenderingState.INSTANCE.getCurrentAlphaTest()));

        if (!requested.isEmpty()) {
            Logger.error("The following uniforms could not be found: [" + requested.stream().sorted(String::compareToIgnoreCase).collect(Collectors.joining(","))+"]");
        }
        return uniforms;
    }

    private static void addDrawUniform(List<UniformWritingHolder> uniforms, Set<String> requested, String name, UniformType type, LongConsumer writer) {
        if (requested.remove(name)) {
            uniforms.add(new UniformWritingHolder(name, type, offset->ptr->writer.accept(ptr+offset)));
        }
    }

    private record TextureWSampler(String name, IntSupplier texture, IntSupplier sampler) { }
    public record ImageSet(String layout, IntConsumer bindingFunction) {

    }
    private static ImageSet createImageSet(IrisRenderingPipeline ipipe, IrisShaderPatch patch) {
        var samplerDataSet = patch.getSamplerSet();
        if (samplerDataSet == null) return null;
        Set<String> samplerNameSet = new LinkedHashSet<>(samplerDataSet.keySet());
        if (samplerNameSet.isEmpty()) return null;
        //Same as iris, the last registration of a name wins
        Map<String, TextureWSampler> samplerSet = new LinkedHashMap<>();
        var packResources = (GlRenderBackend.GlPackResources)ipipe.getPackSamplers().getResources();

        //Built up the external samplers list
        Map<String, IntSupplier> externalTextures = new HashMap<>();
        externalTextures.put("lightmap", LightMapHelper::getLightmapTextureId);


        SamplerHolder samplerBuilder = new SamplerHolder() {
            @Override
            public boolean hasSampler(String s) {
                return samplerNameSet.contains(s);
            }

            @Override
            public boolean addTextureSampler(TextureBinding binding, boolean defaultSampler, String... names) {
                boolean used = false;
                for (var name : names) {
                    if (!samplerNameSet.contains(name)) continue;
                    boolean comparison = samplerDataSet.get(name).endsWith("Shadow");
                    samplerSet.put(name, new TextureWSampler(name, ()->getTextureId(binding), ()->getSamplerId(packResources, binding, comparison)));
                    used = true;
                }
                return used;
            }

            @Override
            public void addExternalSampler(int unit, String... names) {
                for (var name : names) {
                    if (!samplerNameSet.contains(name)) continue;
                    //Voxy doesnt have the external textures bound, the ones not in externalTextures are left unbound
                    var external = externalTextures.get(name);
                    samplerSet.put(name, new TextureWSampler(name, external!=null?external:()->0, ()->0));
                }
            }
        };

        //Unsupported
        ImageHolder imageBuilder = new ImageHolder() {
            @Override
            public boolean hasImage(String s) {
                return false;
            }

            @Override
            public void addTextureImage(Supplier<GpuTextureView> texture, InternalTextureFormat format, String name) {

            }

            @Override
            public void addImage(Supplier<IrisImage> image, InternalTextureFormat format, String name) {

            }
        };

        ipipe.addGbufferOrShadowSamplers(samplerBuilder, imageBuilder, ipipe::getFlippedAfterPrepare, false, true, true, false, WorldRenderTargets.Phase.OPAQUE);

        //samplerSet contains our samplers
        if (samplerSet.size() != samplerNameSet.size()) {
            Logger.error("Did not find all requested samplers. Found [" + String.join(", ", samplerSet.keySet()) + "] expected " + samplerNameSet);
        }

        //TODO: generate a layout (defines) for all the samplers with the correct types

        StringBuilder builder = new StringBuilder();
        TextureWSampler[] samplers = new TextureWSampler[samplerSet.size()];
        int i = 0;
        for (var entry : samplerSet.values()) {
            samplers[i]=entry;

            String samplerType = samplerDataSet.get(entry.name);
            builder.append("layout(binding=(BASE_SAMPLER_BINDING_INDEX+").append(i).append(")) uniform ").append(samplerType).append(" ").append(entry.name).append(";\n");
            i++;
        }


        IntConsumer bindingFunction = base->{
            for (int j = 0; j < samplers.length; j++) {
                int unit = j+base;
                var ts = samplers[j];
                glBindTextureUnit(unit, ts.texture.getAsInt());
                glBindSampler(unit, ts.sampler.getAsInt());
            }
        };
        return new ImageSet(builder.toString(), bindingFunction);
    }

    private static int getTextureId(SamplerHolder.TextureBinding binding) {
        if (binding.image() != null) {
            var image = binding.image().get();
            return image == null ? 0 : Math.toIntExact(image.getView());
        }
        var view = binding.texture().get();
        return view == null ? 0 : ((GlTextureView)view).glId();
    }

    //Mirrors SamplerHolder.TextureBinding#resolve, the comparison mode depends on the type declared in the shader
    private static int getSamplerId(GlRenderBackend.GlPackResources resources, SamplerHolder.TextureBinding binding, boolean comparison) {
        var external = binding.nativeSampler() == null ? null : binding.nativeSampler().get();
        if (external != null && !comparison) {
            return ((com.mojang.renderpearl.backend.opengl.GlSampler)external).getId();
        }
        var state = binding.sampler().get().description();
        return resources.getSampler(new GlSampler.Description(state.linear(), state.linearMips(), state.mipmapped(), comparison, state.clamp()));
    }

    public record SSBOSet(String layout, IntConsumer bindingFunction){}
    private record SSBOBinding(int irisIndex, int bindingOffset) {}
    private static SSBOSet createSSBOLayouts(Int2ObjectMap<String> ssbos, ShaderStorageBufferHolder ssboStore) {
        if (ssboStore == null) return null;//If there is no store, there cannot be any ssbos
        if (ssbos.isEmpty()) return null;
        String header = "";
        if (ssbos.containsKey(-1)) header = ssbos.remove(-1);
        StringBuilder builder = new StringBuilder(header);
        builder.append("\n");
        SSBOBinding[] bindings = new SSBOBinding[ssbos.size()];
        int i = 0;
        for (var entry : ssbos.int2ObjectEntrySet()) {
            var val = entry.getValue();
            bindings[i] = new SSBOBinding(entry.getIntKey(), i);
            builder.append("layout(binding = (BUFFER_BINDING_INDEX_BASE+").append(i).append(")) restrict buffer IrisBufferBinding").append(i);
            builder.append(" ").append(val).append(";\n");
            i++;
        }
        IntConsumer bindingFunction = base->{
            for (var binding : bindings) {
                var slice = ssboStore.getBuffer(binding.irisIndex).slice();
                glBindBufferRange(GL_SHADER_STORAGE_BUFFER, base+binding.bindingOffset, ((GlBuffer)slice.buffer()).handle, slice.offset(), slice.length());
            }
        };
        return new SSBOSet(builder.toString(), bindingFunction);
    }
}
