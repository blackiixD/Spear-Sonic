package com.example.spearshock;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.particle.v1.ParticleFactoryRegistry;
import net.fabricmc.fabric.api.particle.v1.FabricParticleTypes;
import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.particle.EndRodParticle;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.sound.PositionedSoundInstance;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.particle.SimpleParticleType;
import net.minecraft.registry.Registries;
import net.minecraft.registry.Registry;
import net.minecraft.registry.tag.ItemTags;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Spear Sonic (CLIENT-ONLY): onda de choque da lança em camadas 3D, só visual.
 *
 * - Partículas próprias (pixel art em assets/spear-sonic/textures/particle).
 * - A onda é feita de vários anéis de sprites em alturas diferentes (camadas), então
 *   tem volume e aparece certo de qualquer ângulo.
 * - Chão: anel de poeira + anéis brilhantes em 3 camadas.
 * - Ar: 3 anéis em cone perpendicular ao golpe + riscos de velocidade atrás.
 * - Alvo finalizado: flash grande + faíscas em esfera.
 * - Sons: ainda os do jogo (o SFX próprio vem depois).
 */
public class SpearSonicClient implements ClientModInitializer {

    // ===== AJUSTES (mexa aqui) =====
    static final boolean DEBUG = true;
    static final double MIN_SPEED = 5.0;        // b/s mínimos para a onda da investida
    static final double MAX_SPEED = 30.0;       // b/s do efeito máximo
    static final double TELEPORT_LIMIT = 3.0;   // blocos/tick; acima disso conta como teleporte
    static final double DETECT_RANGE = 7.0;
    static final double MIN_AIR_HEIGHT = 1.5;   // altura mínima do alvo no ar (pulo não conta)
    static final float SIZE = 1.0f;             // multiplicador geral do tamanho dos sprites

    // Tamanho base de cada sprite (a partícula "end rod" é bem pequena, por isso valores altos)
    static final float DUST_SIZE = 7.0f;
    static final float SPARK_SIZE = 3.5f;
    static final float FLASH_SIZE = 8.0f;
    static final float KILL_SIZE = 12.0f;

    // ===== Partículas próprias =====
    public static final SimpleParticleType DUST = FabricParticleTypes.simple();
    public static final SimpleParticleType SPARK = FabricParticleTypes.simple();
    public static final SimpleParticleType HITFLASH = FabricParticleTypes.simple();
    public static final SimpleParticleType KILL = FabricParticleTypes.simple();
    public static final SimpleParticleType TOTEM = FabricParticleTypes.simple();
    public static final SimpleParticleType SHIELD = FabricParticleTypes.simple();

    private static Vec3d lastPos = null;
    private static double speed = 0.0;
    private static long tickCount = 0;
    private static final Map<Integer, Long> LAST_FX = new HashMap<>();

    @Override
    public void onInitializeClient() {
        register("dust", DUST);
        register("spark", SPARK);
        register("hitflash", HITFLASH);
        register("kill", KILL);
        register("totem", TOTEM);
        register("shield", SHIELD);

        // Movimento/animação das partículas: reaproveita o comportamento da "end rod"
        // (anima os quadros ao longo da vida e vai freando). As texturas são as nossas.
        ParticleFactoryRegistry reg = ParticleFactoryRegistry.getInstance();
        reg.register(DUST, EndRodParticle.Factory::new);
        reg.register(SPARK, EndRodParticle.Factory::new);
        reg.register(HITFLASH, EndRodParticle.Factory::new);
        reg.register(KILL, EndRodParticle.Factory::new);
        reg.register(TOTEM, EndRodParticle.Factory::new);
        reg.register(SHIELD, EndRodParticle.Factory::new);

        ClientTickEvents.END_CLIENT_TICK.register(SpearSonicClient::onTick);
    }

    private static void register(String name, SimpleParticleType type) {
        Registry.register(Registries.PARTICLE_TYPE, Identifier.of("spear-sonic", name), type);
    }

    // ------------------------------------------------------------------ detecção

    private static void onTick(MinecraftClient client) {
        ClientPlayerEntity player = client.player;
        ClientWorld world = client.world;
        if (player == null || world == null) {
            lastPos = null;
            speed = 0.0;
            return;
        }
        tickCount++;

        Vec3d now = new Vec3d(player.getX(), player.getY(), player.getZ());
        if (lastPos != null) {
            double d = now.distanceTo(lastPos);
            if (d > TELEPORT_LIMIT) {
                speed = 0.0;                              // teleporte: ignora
            } else {
                speed = Math.max(d * 20.0, speed * 0.85); // queda e voo contam
            }
        }
        lastPos = now;

        if (!player.getMainHandStack().isIn(ItemTags.SPEARS)) return;
        boolean charge = player.isUsingItem();
        if (!charge && !player.handSwinging) return;

        Vec3d eye = player.getEyePos();
        Vec3d look = player.getRotationVec(1.0f);
        for (Entity e : world.getOtherEntities(player, player.getBoundingBox().expand(DETECT_RANGE),
                en -> en instanceof LivingEntity)) {
            LivingEntity le = (LivingEntity) e;
            boolean justDied = le.isDead() && le.deathTime <= 1;
            boolean justHurt = le.maxHurtTime > 0 && le.hurtTime >= le.maxHurtTime - 1;
            if (!justHurt && !justDied) continue;

            Vec3d center = le.getBoundingBox().getCenter();
            Vec3d to = center.subtract(eye);
            if (to.length() > DETECT_RANGE) continue;
            if (look.dotProduct(to.normalize()) < 0.5) continue;

            Long last = LAST_FX.get(le.getId());
            if (last != null && tickCount - last < 10) continue;
            LAST_FX.put(le.getId(), tickCount);

            onHit(client, world, player, le, center, charge, justDied);
        }

        if (tickCount % 200 == 0) {
            LAST_FX.entrySet().removeIf(en -> tickCount - en.getValue() > 200);
        }
    }

    private static void onHit(MinecraftClient client, ClientWorld world, ClientPlayerEntity player,
                              LivingEntity target, Vec3d center, boolean charge, boolean died) {
        double height = target.isOnGround() ? 0.0 : heightAboveGround(world, target);
        boolean air = height >= MIN_AIR_HEIGHT;

        if (DEBUG) {
            player.sendMessage(Text.literal(String.format(
                    "[Spear Sonic] %s | %.1f b/s (min %.1f) | %s | altura %.1f%s | %s",
                    charge ? "INVESTIDA" : "ESTOCADA", speed, MIN_SPEED,
                    air ? "AR" : "CHAO", height, died ? " | MORREU" : "",
                    target.getName().getString())), true);
        }

        Vec3d dir = center.subtract(player.getEyePos()).normalize();

        if (!charge) {
            jabEffect(client, center, dir);
            if (died) killEffect(client, center, 0.0);
            return;
        }
        if (speed < MIN_SPEED) return;

        double power = MathHelper.clamp((speed - MIN_SPEED) / (MAX_SPEED - MIN_SPEED), 0.0, 1.0);
        Vec3d feet = new Vec3d(target.getX(), target.getY(), target.getZ());

        if (air) airWave(client, center, dir, power);
        else groundWave(client, feet, power);
        if (died) killEffect(client, center, power);

        float vol = (float) (0.6 + 1.0 * power);
        client.getSoundManager().play(PositionedSoundInstance.master(
                SoundEvents.ENTITY_WARDEN_SONIC_BOOM, (float) (1.2 - 0.4 * power), vol));
    }

    /** Distância do alvo até o chão (até 8 blocos abaixo). */
    private static double heightAboveGround(ClientWorld world, LivingEntity e) {
        BlockPos.Mutable pos = new BlockPos.Mutable(e.getX(), e.getY(), e.getZ());
        for (int i = 0; i <= 8; i++) {
            BlockState s = world.getBlockState(pos);
            if (!s.getCollisionShape(world, pos).isEmpty()) {
                return e.getY() - (pos.getY() + 1);
            }
            pos.move(0, -1, 0);
        }
        return 99.0;
    }

    // ------------------------------------------------------------------ efeitos

    /** Estocada: anelzinho de faíscas, pequeno e sem som. */
    private static void jabEffect(MinecraftClient c, Vec3d center, Vec3d dir) {
        Vec3d[] basis = basis(dir);
        int n = 10;
        for (int i = 0; i < n; i++) {
            double a = Math.PI * 2 * i / n;
            Vec3d r = basis[0].multiply(Math.cos(a)).add(basis[1].multiply(Math.sin(a)));
            spawn(c, SPARK, center, r.multiply(0.14), 8, SPARK_SIZE * 0.5f);
        }
    }

    /**
     * Onda no CHÃO, em 3 camadas:
     *  0) poeira rente ao chão
     *  1) anel brilhante um pouco acima
     *  2) anel alto e fino que sobe de leve
     */
    private static void groundWave(MinecraftClient c, Vec3d feet, double power) {
        double spd = 0.30 + 0.45 * power;
        int n = 18 + (int) (power * 18);
        float k = (float) (1.0 + 0.6 * power);

        for (int i = 0; i < n; i++) {
            double a = Math.PI * 2 * i / n;
            double cx = Math.cos(a), cz = Math.sin(a);

            spawn(c, DUST, feet.add(0, 0.15, 0),
                    new Vec3d(cx * spd * 0.85, 0.02, cz * spd * 0.85), 16, DUST_SIZE * k);

            double a1 = a + Math.PI / n;
            spawn(c, SPARK, feet.add(0, 0.45, 0),
                    new Vec3d(Math.cos(a1) * spd, 0.0, Math.sin(a1) * spd), 12, SPARK_SIZE * k);

            if (i % 2 == 0) {
                spawn(c, SPARK, feet.add(0, 0.90, 0),
                        new Vec3d(cx * spd * 1.1, 0.03, cz * spd * 1.1), 10, SPARK_SIZE * 0.8f * k);
            }
        }
        spawn(c, HITFLASH, feet.add(0, 0.3, 0), Vec3d.ZERO, 8, FLASH_SIZE * k);
    }

    /**
     * Onda no AR: 3 anéis perpendiculares ao golpe, formando um cone
     * (os de trás se abrem mais rápido) + riscos de velocidade atrás.
     */
    private static void airWave(MinecraftClient c, Vec3d center, Vec3d dir, double power) {
        Vec3d[] b = basis(dir);
        double spd = 0.30 + 0.45 * power;
        int n = 20 + (int) (power * 20);
        float k = (float) (1.0 + 0.6 * power);

        for (int layer = 0; layer < 3; layer++) {
            Vec3d origin = center.subtract(dir.multiply(0.4 * layer));   // camadas para trás
            double s = spd * (0.6 + 0.3 * layer);                        // as de trás abrem mais
            for (int i = 0; i < n; i++) {
                double a = Math.PI * 2 * i / n + layer * 0.15;
                Vec3d r = b[0].multiply(Math.cos(a)).add(b[1].multiply(Math.sin(a)));
                spawn(c, SPARK, origin, r.multiply(s).subtract(dir.multiply(0.04)),
                        12 - layer, SPARK_SIZE * k * (1.0f - 0.15f * layer));
            }
        }

        // riscos de velocidade: 4 linhas de faíscas que ficam para trás
        for (int s = 0; s < 4; s++) {
            double a = Math.PI / 2 * s;
            Vec3d lateral = b[0].multiply(Math.cos(a) * 0.5).add(b[1].multiply(Math.sin(a) * 0.5));
            for (int j = 0; j < 5; j++) {
                Vec3d p = center.add(lateral).subtract(dir.multiply(0.4 * j));
                spawn(c, SPARK, p, dir.multiply(-(0.30 + 0.25 * power)), 10, SPARK_SIZE * 0.6f * k);
            }
        }
        spawn(c, HITFLASH, center, Vec3d.ZERO, 8, FLASH_SIZE * k);
    }

    /** Alvo finalizado: flash grande + faíscas em todas as direções. */
    private static void killEffect(MinecraftClient c, Vec3d center, double power) {
        spawn(c, KILL, center, Vec3d.ZERO, 10, KILL_SIZE * (float) (1.0 + 0.6 * power));
        ThreadLocalRandom rnd = ThreadLocalRandom.current();
        for (int i = 0; i < 14; i++) {
            Vec3d d = new Vec3d(rnd.nextDouble(-1, 1), rnd.nextDouble(-1, 1), rnd.nextDouble(-1, 1));
            if (d.lengthSquared() < 1.0E-4) continue;
            d = d.normalize().multiply(0.25 + 0.2 * rnd.nextDouble());
            spawn(c, SPARK, center, d, 14, SPARK_SIZE * 0.7f);
        }
    }

    // ------------------------------------------------------------------ utilitários

    /** Cria a partícula, define vida e tamanho. */
    private static void spawn(MinecraftClient c, SimpleParticleType type, Vec3d p, Vec3d v, int age, float size) {
        Particle part = c.particleManager.addParticle(type, p.x, p.y, p.z, v.x, v.y, v.z);
        if (part != null) {
            part.setMaxAge(age);
            part.scale(size * SIZE);
        }
    }

    /** Dois vetores perpendiculares à direção (base do anel em pé). */
    private static Vec3d[] basis(Vec3d dir) {
        Vec3d ref = Math.abs(dir.y) > 0.99 ? new Vec3d(1, 0, 0) : new Vec3d(0, 1, 0);
        Vec3d u = dir.crossProduct(ref).normalize();
        Vec3d v = dir.crossProduct(u).normalize();
        return new Vec3d[]{u, v};
    }

    /*
     * NOTAS (se der erro ao compilar):
     * - EndRodParticle.Factory pode se chamar EndRodParticle.Provider/Factory conforme o mapping.
     * - part.setMaxAge(...) e part.scale(...) podem ter outro nome em Particle na 1.21.11.
     * - le.maxHurtTime / hurtTime / deathTime / isDead() / player.handSwinging: nomes do Yarn.
     * - client.particleManager pode ser client.getParticleManager().
     * - Os JSON de partículas ficam em assets/spear-sonic/particles/ (vão no zip).
     */
}
