package particleengine;

import com.fs.starfarer.api.combat.ViewportAPI;
import com.fs.starfarer.api.util.Pair;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.*;

import java.nio.FloatBuffer;
import java.util.SortedSet;
import java.util.TreeSet;

class ParticleAllocator {
    /** In number of floats. */
    private static final int INITIAL_BUFFER_SIZE = 4096, MAX_BUFFER_SIZE = 2 << 29 - 1;
    private static final float COMPACTION_INTERVAL = 10f;
    /**
     * If the fraction of live particles in {@code combinedBuffer} is less than this number,
     * will reallocate the buffer.
     */
    private static final float REFACTOR_FILL_FRACTION = 0.5f;
    /**
     * If an allocated cluster is compatible with the previous cluster in the buffer (that is, it dies earlier than the
     * previous cluster's death time + {@code CLUSTER_DESTRUCTION_DELAY}), they will be merged.
     * This will happen unless the previous cluster's size exceeds {@code MAX_COALESCE_SIZE},
     * to avoid adversarial scenarios in which a single long-living particle gets merged with many short-lived particles,
     * unnecessarily prolonging the life of all of those short-lived particles.
     */
    private static final int MAX_COALESCE_SIZE = 512 * Particles.FLOATS_PER_PARTICLE;
    /**
     * Delay, in seconds, after the last particle in a cluster dies before that cluster is cleaned up.
     */
    private static final float CLUSTER_DESTRUCTION_DELAY = 3f;

    private int bufferSize = INITIAL_BUFFER_SIZE;
    int bufferPosition = 0;
    private final SortedSet<AllocatedClusterData> allocatedClusters = new TreeSet<>();
    private AllocatedClusterData lastAllocated = null;
    private int particleCount = 0;
    private float lastReallocationCampaignTime = 0f, lastReallocationCombatTime = 0f;
    protected final int vao, vbo;
    protected final ParticleType type;

    /**
     * Sets up an empty buffer with {@value INITIAL_BUFFER_SIZE} elements.
     */
    public ParticleAllocator(ParticleType type) {
        this.type = type;
        vao = GL30.glGenVertexArrays();
        GL30.glBindVertexArray(vao);

        vbo = GL15.glGenBuffers();
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vbo);

        int offset = 0;
        for (int i = 0; i < Particles.VERTEX_ATTRIB_SIZES.length; i++) {
            GL20.glEnableVertexAttribArray(i);
            GL20.glVertexAttribPointer(i, Particles.VERTEX_ATTRIB_SIZES[i], GL11.GL_FLOAT, false, Particles.BYTES_PER_PARTICLE, offset);
            GL33.glVertexAttribDivisor(i, 1);
            offset += Particles.VERTEX_ATTRIB_SIZES[i] * Particles.FLOAT_SIZE;
        }

        FloatBuffer initialBuffer = BufferUtils.createFloatBuffer(INITIAL_BUFFER_SIZE);
        GL15.glBufferData(GL15.GL_ARRAY_BUFFER, initialBuffer, GL15.GL_DYNAMIC_DRAW);

        GL30.glBindVertexArray(0);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
    }

    private void registerParticleCreation(final AllocatedClusterData clusterData) {
        int count = clusterData.sizeInFloats / Particles.FLOATS_PER_PARTICLE;
        particleCount += count;
        // See if we can merge this cluster with the previously generated one
        int mergedSize;
        if (lastAllocated != null
                && (mergedSize = lastAllocated.sizeInFloats + count*Particles.FLOATS_PER_PARTICLE) <= MAX_COALESCE_SIZE
                && lastAllocated.deathTime + CLUSTER_DESTRUCTION_DELAY >= clusterData.deathTime
                && lastAllocated.locationInBuffer + lastAllocated.sizeInFloats == clusterData.locationInBuffer) {
            // This shouldn't be needed since generation time should always be current time,
            // so lastAllocated 's generation time should always be smaller.
            // But update the generation time just in case
            lastAllocated.updateGenerationTime(Math.min(lastAllocated.generationTime, clusterData.generationTime));
            lastAllocated.updateSize(mergedSize);
        }
        else {
            allocatedClusters.add(clusterData);
            lastAllocated = clusterData;
            Particles.doLater(() ->
                    registerParticleDeath(clusterData), clusterData.deathTime - clusterData.generationTime + CLUSTER_DESTRUCTION_DELAY);
        }
    }

    private void registerParticleDeath(AllocatedClusterData clusterData) {
        allocatedClusters.remove(clusterData);
        particleCount -= clusterData.sizeInFloats / Particles.FLOATS_PER_PARTICLE;
        // Delete this allocator if there are no particles left
        if (particleCount <= 0) {
            Particles.removeType(type);
            return;
        }

        int particleCountInBuffer = bufferPosition / Particles.FLOATS_PER_PARTICLE;
        Particles particles = Particles.getInstance();
        if (particles == null) {
            return;
        }

        if (particleCount < REFACTOR_FILL_FRACTION * particleCountInBuffer
                && particles.currentCampaignTime - lastReallocationCampaignTime
                + particles.currentCombatTime - lastReallocationCombatTime >= COMPACTION_INTERVAL) {
            lastReallocationCampaignTime = particles.currentCampaignTime;
            lastReallocationCombatTime = particles.currentCombatTime;
            reallocateBuffer();
        }
    }

    private void reallocateBuffer() {
        int tempVbo = GL15.glGenBuffers();
        GL15.glBindBuffer(GL31.GL_COPY_READ_BUFFER, vbo);
        GL15.glBindBuffer(GL31.GL_COPY_WRITE_BUFFER, tempVbo);
        GL15.glBufferData(GL31.GL_COPY_WRITE_BUFFER, (long) bufferPosition * Particles.FLOAT_SIZE, GL15.GL_STREAM_DRAW);
        GL31.glCopyBufferSubData(
                GL31.GL_COPY_READ_BUFFER,
                GL31.GL_COPY_WRITE_BUFFER,
                0,
                0,
                (long) bufferPosition * Particles.FLOAT_SIZE);

        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vbo);
        GL15.glBufferData(GL15.GL_ARRAY_BUFFER, (long) bufferSize * Particles.FLOAT_SIZE, GL15.GL_DYNAMIC_DRAW);
        GL15.glBindBuffer(GL31.GL_COPY_READ_BUFFER, tempVbo);
        GL15.glBindBuffer(GL31.GL_COPY_WRITE_BUFFER, vbo);
        int newBufferPosition = 0;
        for (AllocatedClusterData clusterData : allocatedClusters) {
            GL31.glCopyBufferSubData(
                    GL31.GL_COPY_READ_BUFFER,
                    GL31.GL_COPY_WRITE_BUFFER,
                    (long) clusterData.locationInBuffer * Particles.FLOAT_SIZE,
                    (long) newBufferPosition * Particles.FLOAT_SIZE,
                    (long) clusterData.sizeInFloats * Particles.FLOAT_SIZE);
            clusterData.updateLocation(newBufferPosition);
            newBufferPosition += clusterData.sizeInFloats;
        }
        bufferPosition = newBufferPosition;

        GL15.glBindBuffer(GL31.GL_COPY_READ_BUFFER, 0);
        GL15.glBindBuffer(GL31.GL_COPY_WRITE_BUFFER, 0);
        GL15.glDeleteBuffers(tempVbo);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
    }

    void allocateParticles(IEmitter emitter, int count, int startIndex, float startTime, ViewportAPI viewport, boolean isCombat) {
        Pair<FloatBuffer, Float> bufferAndLife = emitter.generate(count, startIndex, startTime, viewport, isCombat);
        // If buffer data is null, that means the emitter was out of bounds and no particles should be generated
        if (bufferAndLife == null) {
            return;
        }

        FloatBuffer buffer = bufferAndLife.one;

        long requiredSize = bufferPosition + buffer.limit();
        int allocatedLocation = bufferPosition;
        // Current buffer is big enough to fit this emitter
        if (requiredSize <= bufferSize) {
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vbo);
            GL15.glBufferSubData(GL15.GL_ARRAY_BUFFER, (long) bufferPosition*Particles.FLOAT_SIZE, buffer);
        }
        // Current buffer is too small, we must create a new buffer
        else {
            // Too many particles, can't allocate
            if (bufferSize >= MAX_BUFFER_SIZE) {
                GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
                return;
            }

            int newSize = Utils.nearestBiggerPowerOfTwo(requiredSize, INITIAL_BUFFER_SIZE, MAX_BUFFER_SIZE);

            int tempVbo = 0;
            if (bufferPosition > 0) {
                tempVbo = GL15.glGenBuffers();
                GL15.glBindBuffer(GL31.GL_COPY_READ_BUFFER, vbo);
                GL15.glBindBuffer(GL31.GL_COPY_WRITE_BUFFER, tempVbo);
                GL15.glBufferData(GL31.GL_COPY_WRITE_BUFFER, (long) bufferPosition * Particles.FLOAT_SIZE, GL15.GL_STREAM_DRAW);
                GL31.glCopyBufferSubData(
                        GL31.GL_COPY_READ_BUFFER,
                        GL31.GL_COPY_WRITE_BUFFER,
                        0,
                        0,
                        (long) bufferPosition * Particles.FLOAT_SIZE);
            }

            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vbo);
            GL15.glBufferData(GL15.GL_ARRAY_BUFFER, (long) newSize * Particles.FLOAT_SIZE, GL15.GL_DYNAMIC_DRAW);
            if (bufferPosition > 0) {
                GL15.glBindBuffer(GL31.GL_COPY_READ_BUFFER, tempVbo);
                GL15.glBindBuffer(GL31.GL_COPY_WRITE_BUFFER, vbo);
                GL31.glCopyBufferSubData(
                        GL31.GL_COPY_READ_BUFFER,
                        GL31.GL_COPY_WRITE_BUFFER,
                        0,
                        0,
                        (long) bufferPosition * Particles.FLOAT_SIZE);
            }
            GL15.glBufferSubData(GL15.GL_ARRAY_BUFFER, (long) bufferPosition * Particles.FLOAT_SIZE, buffer);
            GL15.glBindBuffer(GL31.GL_COPY_READ_BUFFER, 0);
            GL15.glBindBuffer(GL31.GL_COPY_WRITE_BUFFER, 0);
            if (tempVbo != 0) {
                GL15.glDeleteBuffers(tempVbo);
            }
            bufferSize = newSize;
        }
        bufferPosition = (int) requiredSize;
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);

        AllocatedClusterData clusterData =
                new AllocatedClusterData(
                        allocatedLocation,
                        count * Particles.FLOATS_PER_PARTICLE,
                        startTime,
                        startTime + bufferAndLife.two);
        registerParticleCreation(clusterData);
    }

    int getVAO() {return vao;}
    int getVBO() {return vbo;}

    private static class AllocatedClusterData implements Comparable<AllocatedClusterData> {
        private int locationInBuffer, sizeInFloats;
        private float generationTime;
        private final float deathTime;

        private AllocatedClusterData(int locationInBuffer, int size, float generationTime, float deathTime) {
            this.locationInBuffer = locationInBuffer;
            this.sizeInFloats = size;
            this.generationTime = generationTime;
            this.deathTime = deathTime;
        }

        private void updateLocation(int newLocationInBuffer) {
            locationInBuffer = newLocationInBuffer;
        }

        private void updateGenerationTime(float newGenerationTime) {generationTime = newGenerationTime;}

        private void updateSize(int newSize) {
            sizeInFloats = newSize;
        }

        @Override
        public int compareTo(AllocatedClusterData o) {
            return Integer.compare(locationInBuffer, o.locationInBuffer);
        }
    }
}
