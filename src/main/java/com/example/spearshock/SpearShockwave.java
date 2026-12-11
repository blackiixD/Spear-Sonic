package com.example.spearshock;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.sound.PositionedSoundInstance;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.particle.ParticleEffect;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.registry.tag.ItemTags;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

import java.util.HashMap;
import java.util.Map;

/**
 * Spear Sonic (CLIENT-ONLY): efeitos visuais da lança conforme a velocidade.
 */
public class SpearSonicClient implements ClientModInitializer {

    // ===== AJUSTES (mexa aqui) =====
    static final boolean DEBUG = true;          
    static final double MIN_SPEED = 5.0;        
    static final double MAX_SPEED = 30.0;       
    static final double TELEPORT_LIMIT = 3.0;   
    static final double DETECT_RANGE = 7.0;     

    private static Vec3d lastPos = null;
    private static double speed = 0.0;          
    private static long tickCount = 0;
    private static final Map<Integer, Long> LAST_FX = new HashMap<>(); 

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

        Vec3d now = new Vec3d(player.getX(), player.getY(), player.getZ());
        if (lastPos != null) {
            double d = now.distanceTo(lastPos);
            if (d > TELEPORT_LIMIT) {
                speed = 0.0;
            } else {
                speed = Math.max(d * 20.0, speed * 0.85);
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
            boolean justHurt = le.maxHurtTime > 0 && le.hurtTime >= le.maxHurtTime - 1;
            boolean justDied = le.isDead() && le.deathTime <= 1;
            if (!justHurt && !justDied) continue;

            Vec3d center = le.getBoundingBox().getCenter();
            Vec3d to = center.subtract(eye);
            if (to.length() > DETECT_RANGE) continue;
            if (look.dotProduct(to.normalize()) < 0.5) continue; 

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
            jabEffect(client, center, dir);      
            return;
        }
        if (speed < MIN_SPEED) return;

        double power = MathHelper.clamp((speed - MIN_SPEED) / (MAX_SPEED - MIN_SPEED), 0.0, 1.0);
        shockwave(client, center, dir, power);
    }

    private static void jabEffect(MinecraftClient client, Vec3d center, Vec3d dir) {
        ring(client, ParticleTypes.CRIT, center, dir, 12, 0.25);
    }

    private static void shockwave(MinecraftClient client, Vec3d center, Vec3d dir, double power) {
        client.particleManager.addParticle(ParticleTypes.SONIC_BOOM, center.x, center.y, center.z, 0, 0, 0);

        int points = 24 + (int) (power * 40);
        ring(client, ParticleTypes.CLOUD, center, dir, points, 0.3 + 0.5 * power);
        if (power > 0.5) {
            ring(client, ParticleTypes.END_ROD, center, dir, points, 0.15 + 0.3 * power);
        }

        // CORRIGIDO: master alterado para ui (disponível no Yarn 1.21+)
        client.getSoundManager().play(PositionedSoundInstance.ui(
                SoundEvents.ENTITY_WARDEN_SONIC_BOOM, (float) (1.2 - 0.4 * power)));
        client.getSoundManager().play(PositionedSoundInstance.ui(
                SoundEvents.ENTITY_LIGHTNING_BOLT_THUNDER, (float) (1.6 - 0.6 * power)));
    }

    private static void ring(MinecraftClient client, ParticleEffect type, Vec3d center,
                             Vec3d dir, int points, double spd) {
        Vec3d ref = Math.abs(dir.y) > 0.99 ? new Vec3d(1, 0, 0) : new Vec3d(0, 1, 0);
        Vec3d u = dir.crossProduct(ref).normalize();
        Vec3d v = dir.crossProduct(u).normalize();
        for (int i = 0; i < points; i++) {
            double a = (Math.PI * 2 * i) / points;
            Vec3d r = u.multiply(Math.cos(a)).add(v.multiply(Math.sin(a)));
            client.particleManager.addParticle(type, center.x, center.y, center.z,
                    r.x * spd, r.y * spd, r.z * spd);
        }
    }
}
