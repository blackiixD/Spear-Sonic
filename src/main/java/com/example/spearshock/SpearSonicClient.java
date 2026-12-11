package com.example.spearshock;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.particle.ParticleEffect;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.registry.tag.ItemTags;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

import java.util.HashMap;
import java.util.Map;

/**
 * Spear Sonic (CLIENT-ONLY): efeitos visuais da lança conforme a velocidade.
 * Não causa dano, não empurra ninguém e não precisa estar no servidor:
 * só você vê os efeitos, então funciona em qualquer servidor.
 *
 * Como detecta o acerto: a cada tick do cliente, procura um mob/jogador perto e
 * na sua frente que acabou de levar dano (ou morreu) enquanto você ataca com a lança.
 */
public class SpearSonicClient implements ClientModInitializer {

    // ===== AJUSTES (mexa aqui) =====
    static final boolean DEBUG = true;          // mostra info na action bar a cada acerto
    static final double MIN_SPEED = 5.0;        // b/s mínimos para a onda da investida
    static final double MAX_SPEED = 30.0;       // b/s do efeito máximo
    static final double JAB_MIN_SPEED = 4.4;    // b/s mínimos para a estocada (andar ~4.3, correr ~5.6)
    static final double SPEED_DECAY = 0.75;     // quanto da velocidade antiga sobra por tick (menor = esquece mais rápido)
    static final double TELEPORT_LIMIT = 3.0;   // blocos por tick; acima disso conta como teleporte
    static final double DETECT_RANGE = 7.0;     // alcance para procurar o alvo atingido

    private static Vec3d lastPos = null;
    private static double speed = 0.0;          // blocos por segundo (b/s)
    private static long tickCount = 0;
    private static final Map<Integer, Long> LAST_FX = new HashMap<>(); // evita repetir o efeito no mesmo acerto

    @Override
    public void onInitializeClient() {
        ClientTickEvents.END_CLIENT_TICK.register(SpearSonicClient::onTick);
    }

    private static void onTick(MinecraftClient client) {
        ClientPlayerEntity player = client.player;
        ClientWorld world = client.world;
        if (player == null || world == null) {
            lastPos = null;
            speed = 0.0;
            return;
        }
        tickCount++;

        // 1) Velocidade em b/s (queda e voo contam; teleporte é ignorado).
        Vec3d now = new Vec3d(player.getX(), player.getY(), player.getZ());
        if (lastPos != null) {
            double d = now.distanceTo(lastPos);
            if (d > TELEPORT_LIMIT) {
                speed = 0.0;
            } else {
                speed = Math.max(d * 20.0, speed * SPEED_DECAY);
            }
        }
        lastPos = now;

        // 2) Só continua se estiver com lança e atacando (clique = estocada, segurar = investida).
        if (!player.getMainHandStack().isIn(ItemTags.SPEARS)) return;
        boolean charge = player.isUsingItem();
        if (!charge && !player.handSwinging) return;

        // 3) Procura alguém na frente que acabou de levar dano ou morrer.
        Vec3d eye = player.getEyePos();
        Vec3d look = player.getRotationVec(1.0f);
        for (Entity e : world.getOtherEntities(player, player.getBoundingBox().expand(DETECT_RANGE),
                en -> en instanceof LivingEntity)) {
            LivingEntity le = (LivingEntity) e;
            boolean justHurt = le.maxHurtTime > 0 && le.hurtTime >= le.maxHurtTime - 1;
            boolean justDied = le.isDead() && le.deathTime <= 1;
            if (!justHurt && !justDied) continue;

            Vec3d center = le.getBoundingBox().getCenter();
            Vec3d to = center.subtract(eye);
            if (to.length() > DETECT_RANGE) continue;
            if (look.dotProduct(to.normalize()) < 0.5) continue; // precisa estar na sua frente

            Long last = LAST_FX.get(le.getId());
            if (last != null && tickCount - last < 10) continue;
            LAST_FX.put(le.getId(), tickCount);

            onHit(client, player, le, center, charge);
        }

        if (tickCount % 200 == 0) {
            LAST_FX.entrySet().removeIf(en -> tickCount - en.getValue() > 200);
        }
    }

    private static void onHit(MinecraftClient client, ClientPlayerEntity player,
                              LivingEntity target, Vec3d center, boolean charge) {
        if (DEBUG) {
            player.sendMessage(Text.literal(String.format(
                    "[Spear Sonic] %s | %.1f b/s (min %.1f) | alvo: %s",
                    charge ? "INVESTIDA" : "ESTOCADA", speed, MIN_SPEED, target.getName().getString())), true);
        }

        Vec3d dir = center.subtract(player.getEyePos()).normalize();

        if (!charge) {
            if (speed < JAB_MIN_SPEED) return;   // estocada parada/devagar não gera efeito
            double jabPower = MathHelper.clamp((speed - JAB_MIN_SPEED) / (MAX_SPEED - JAB_MIN_SPEED), 0.0, 1.0);
            jabEffect(client, center, dir, jabPower); // estocada: efeito pequeno, sem som
            return;
        }
        if (speed < MIN_SPEED) return;

        double power = MathHelper.clamp((speed - MIN_SPEED) / (MAX_SPEED - MIN_SPEED), 0.0, 1.0);
        shockwave(client, center, dir, power);
    }

    /** Estocada: arco de proa pequeno na ponta da lança + 2 riscos de velocidade atrás, sem som. */
    private static void jabEffect(MinecraftClient client, Vec3d center, Vec3d dir, double power) {
        Vec3d[] b = basis(dir);
        double width = 0.35 + 0.4 * power;
        double depth = 0.35 + 0.3 * power;
        double drift = 0.08 + 0.1 * power;
        bowArc(client, ParticleTypes.END_ROD, center, dir, b[1], 14, width, depth, drift);
        speedLines(client, center, dir, b[0], b[1], 2, 1.0 + 0.8 * power, 0.3 + 0.2 * power);
    }

    /** Investida: estrondo + anéis vertical que se expandem. Quanto mais rápido, maior. */
    private static void shockwave(MinecraftClient client, Vec3d center, Vec3d dir, double power) {
        client.particleManager.addParticle(ParticleTypes.SONIC_BOOM, center.x, center.y, center.z, 0, 0, 0);

        // Arco de proa (cone) em dois planos: vertical e horizontal, como no desenho.
        Vec3d[] b = basis(dir);
        int points = 20 + (int) (power * 20);
        double width = 0.5 + 0.9 * power;
        double depth = 0.6 + 0.8 * power;
        double drift = 0.15 + 0.25 * power;
        bowArc(client, ParticleTypes.END_ROD, center, dir, b[1], points, width, depth, drift);
        bowArc(client, ParticleTypes.END_ROD, center, dir, b[0], points, width, depth, drift);
        if (power > 0.4) {
            bowArc(client, ParticleTypes.CLOUD, center, dir, b[1], points, width * 1.3, depth * 1.2, drift * 0.8);
            bowArc(client, ParticleTypes.CLOUD, center, dir, b[0], points, width * 1.3, depth * 1.2, drift * 0.8);
        }
        speedLines(client, center, dir, b[0], b[1], 4 + (int) (power * 4), 1.5 + 1.5 * power, 0.4 + 0.3 * power);

        ClientWorld world = client.world;
        if (world == null) return;

        float vol = (float) (0.6 + 1.0 * power);
        world.playSoundClient(center.x, center.y, center.z,
                SoundEvents.ENTITY_WARDEN_SONIC_BOOM, SoundCategory.PLAYERS,
                vol, (float) (1.2 - 0.4 * power), false);
        world.playSoundClient(center.x, center.y, center.z,
                SoundEvents.ENTITY_LIGHTNING_BOLT_THUNDER, SoundCategory.PLAYERS,
                vol, (float) (1.6 - 0.6 * power), false);
    }

    /** Base perpendicular à direção do golpe: [0] = lateral (horizontal), [1] = "para cima". */
    private static Vec3d[] basis(Vec3d dir) {
        Vec3d ref = Math.abs(dir.y) > 0.99 ? new Vec3d(1, 0, 0) : new Vec3d(0, 1, 0);
        Vec3d side = dir.crossProduct(ref).normalize();
        Vec3d up = side.crossProduct(dir).normalize();
        return new Vec3d[]{side, up};
    }

    /**
     * Arco de proa: curva em "<" com a ponta na direção do golpe (vértice no alvo) e as pontas
     * abertas para trás. 'axis' é o eixo em que o arco se abre (lateral ou vertical).
     */
    private static void bowArc(MinecraftClient client, ParticleEffect type, Vec3d center, Vec3d dir,
                               Vec3d axis, int points, double width, double depth, double drift) {
        for (int i = 0; i < points; i++) {
            double t = -1.0 + 2.0 * i / (points - 1);
            double back = depth * (t * t);   // 0 no vértice, 'depth' nas pontas (para trás)
            Vec3d p = center.add(axis.multiply(t * width)).subtract(dir.multiply(back));
            Vec3d v = dir.multiply(drift).add(axis.multiply(t * drift * 0.4));
            client.particleManager.addParticle(type, p.x, p.y, p.z, v.x, v.y, v.z);
        }
    }

    /** Riscos de velocidade: fileiras de partículas paradas atrás do alvo, ao longo do golpe. */
    private static void speedLines(MinecraftClient client, Vec3d center, Vec3d dir, Vec3d side, Vec3d up,
                                   int lines, double length, double spread) {
        for (int i = 0; i < lines; i++) {
            double a = Math.PI / 2 + (Math.PI * 2 * i) / lines;   // i=0 é "em cima"
            Vec3d off = side.multiply(Math.cos(a) * spread).add(up.multiply(Math.sin(a) * spread));
            for (int k = 0; k < 6; k++) {
                double back = 0.3 + length * k / 5.0;
                Vec3d p = center.add(off).subtract(dir.multiply(back));
                client.particleManager.addParticle(ParticleTypes.END_ROD, p.x, p.y, p.z,
                        -dir.x * 0.01, -dir.y * 0.01, -dir.z * 0.01);
            }
        }
    }

    /*
     * NOTAS (se der erro ao compilar):
     * - le.maxHurtTime / hurtTime / deathTime / isDead() e player.handSwinging: nomes do Yarn 1.21.11.
     * - client.particleManager pode ser client.getParticleManager() dependendo do mapping.
     * - world.playSoundClient(x, y, z, SoundEvent, SoundCategory, volume, pitch, useDistance).
     */
}
