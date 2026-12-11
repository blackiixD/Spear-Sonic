package com.example.spearshock;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.damage.DamageSource;
import net.minecraft.item.ItemStack;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.registry.tag.ItemTags;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Lança + velocidade = onda de choque.
 * Quanto mais rápido o jogador estiver ao acertar, maior o raio, o dano e o empurrão.
 * A onda é um anel VERTICAL (perpendicular à direção do golpe), diferente da mace.
 *
 * Feito para Minecraft 1.21.11 (Yarn). Se algum nome der erro, veja as notas no fim do arquivo.
 */
public class SpearShockwave implements ModInitializer {

    // ===== AJUSTES (mexa aqui) =====
    // Velocidades em BLOCOS POR SEGUNDO (b/s), a mesma unidade dos mods de speedometer.
    // Referência: andar ~4,3 | correr ~5,6 | correr + pular ~7 | cavalo/elytra: 15+
    static final boolean DEBUG     = true;  // mostra na tela (action bar) o que o mod "viu" em cada acerto
    static final double MIN_SPEED  = 5.0;   // b/s mínimos para ativar a onda (valor baixo para teste)
    static final double MAX_SPEED  = 30.0;  // a partir daqui o impacto é o máximo
    static final double MIN_RADIUS = 2.0;
    static final double MAX_RADIUS = 7.0;
    static final float  MIN_DAMAGE = 2.0f;
    static final float  MAX_DAMAGE = 14.0f;
    static final double MAX_PUSH   = 1.6;

    private static final Map<UUID, Vec3d> LAST_POS = new HashMap<>();
    private static final Map<UUID, Double> SPEED = new HashMap<>();
    private static boolean inShockwave = false; // evita a onda causar outra onda

    @Override
    public void onInitialize() {
        // 1) Mede a velocidade de cada jogador no servidor, em blocos por segundo
        //    (distância percorrida no tick x 20 ticks por segundo).
        //    Guarda o pico recente, com queda gradual, porque o acerto acontece
        //    depois do movimento do tick.
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            for (ServerPlayerEntity p : server.getPlayerManager().getPlayerList()) {
                Vec3d now = new Vec3d(p.getX(), p.getY(), p.getZ());
                Vec3d last = LAST_POS.put(p.getUuid(), now);
                if (last != null) {
                    double s = now.distanceTo(last) * 20.0; // blocos/tick -> blocos/segundo
                    double prev = SPEED.getOrDefault(p.getUuid(), 0.0);
                    SPEED.put(p.getUuid(), Math.max(s, prev * 0.85));
                }
            }
        });

        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            UUID id = handler.getPlayer().getUuid();
            LAST_POS.remove(id);
            SPEED.remove(id);
        });

        // 2) Quando alguém leva dano, vê se foi um jogador com lança em velocidade.
        ServerLivingEntityEvents.AFTER_DAMAGE.register(
            (entity, source, baseDamageTaken, damageTaken, blocked) ->
                onHit(entity, source, damageTaken, blocked));
    }

    private static void onHit(LivingEntity target, DamageSource source, float damageTaken, boolean blocked) {
        if (inShockwave) return;
        if (!(source.getAttacker() instanceof ServerPlayerEntity player)) return;
        if (!(target.getEntityWorld() instanceof ServerWorld world)) return;

        ItemStack held = player.getMainHandStack();
        if (!held.isIn(ItemTags.SPEARS)) return;

        double speed = SPEED.getOrDefault(player.getUuid(), 0.0);
        // Segurando o botão direito = investida (charge). Sem segurar = estocada (clique esquerdo).
        boolean charge = player.isUsingItem();

        if (DEBUG) {
            player.sendMessage(Text.literal(String.format(
                    "[Spear Sonic] %s | %.1f b/s (min %.1f) | dano %.1f%s",
                    charge ? "INVESTIDA" : "ESTOCADA", speed, MIN_SPEED, damageTaken,
                    blocked ? " | bloqueado" : "")), true);
        }

        if (blocked || damageTaken <= 0) return;

        if (!charge) {
            jabEffect(world, player, target);   // estocada: só um efeito pequeno, sem som
            return;
        }

        if (speed < MIN_SPEED) return;

        double power = MathHelper.clamp((speed - MIN_SPEED) / (MAX_SPEED - MIN_SPEED), 0.0, 1.0);
        shockwave(world, player, target, power);
    }

    /** Efeito pequeno da estocada: um anelzinho de partículas no alvo. Sem som. */
    private static void jabEffect(ServerWorld world, ServerPlayerEntity player, LivingEntity target) {
        Vec3d center = target.getBoundingBox().getCenter();
        Vec3d dir = center.subtract(player.getEyePos()).normalize();
        Vec3d ref = Math.abs(dir.y) > 0.99 ? new Vec3d(1, 0, 0) : new Vec3d(0, 1, 0);
        Vec3d u = dir.crossProduct(ref).normalize();
        Vec3d v = dir.crossProduct(u).normalize();
        int points = 12;
        for (int i = 0; i < points; i++) {
            double a = (Math.PI * 2 * i) / points;
            Vec3d r = u.multiply(Math.cos(a)).add(v.multiply(Math.sin(a)));
            world.spawnParticles(ParticleTypes.CRIT, center.x, center.y, center.z, 0, r.x, r.y, r.z, 0.25);
        }
    }

    private static void shockwave(ServerWorld world, ServerPlayerEntity player, LivingEntity target, double power) {
        Vec3d center = target.getBoundingBox().getCenter();
        Vec3d dir = center.subtract(player.getEyePos()).normalize();

        double radius = MathHelper.lerp(power, MIN_RADIUS, MAX_RADIUS);
        float dmg = (float) MathHelper.lerp(power, MIN_DAMAGE, MAX_DAMAGE);
        double push = MAX_PUSH * (0.35 + 0.65 * power);

        // Base do anel vertical: dois vetores perpendiculares à direção do golpe.
        Vec3d ref = Math.abs(dir.y) > 0.99 ? new Vec3d(1, 0, 0) : new Vec3d(0, 1, 0);
        Vec3d u = dir.crossProduct(ref).normalize();
        Vec3d v = dir.crossProduct(u).normalize();

        // ---- Visual: estrondo + anel de partículas que se expande ----
        world.spawnParticles(ParticleTypes.SONIC_BOOM, center.x, center.y, center.z, 1, 0, 0, 0, 0);
        int points = 24 + (int) (power * 40);
        for (int i = 0; i < points; i++) {
            double a = (Math.PI * 2 * i) / points;
            Vec3d r = u.multiply(Math.cos(a)).add(v.multiply(Math.sin(a)));
            // count = 0: (x,y,z) viram a direção e o último valor é a velocidade
            world.spawnParticles(ParticleTypes.CLOUD, center.x, center.y, center.z,
                    0, r.x, r.y, r.z, 0.3 + 0.5 * power);
        }

        // ---- Som: quanto mais rápido, mais alto e mais grave ----
        float vol = (float) (1.0 + 2.0 * power);
        world.playSound(null, center.x, center.y, center.z,
                SoundEvents.ENTITY_WARDEN_SONIC_BOOM, SoundCategory.PLAYERS, vol, (float) (1.2 - 0.4 * power));
        world.playSound(null, center.x, center.y, center.z,
                SoundEvents.ENTITY_LIGHTNING_BOLT_THUNDER, SoundCategory.PLAYERS, vol, (float) (1.6 - 0.6 * power));

        // ---- Dano e empurrão em área ----
        Box box = new Box(center, center).expand(radius);
        inShockwave = true;
        try {
            for (Entity e : world.getOtherEntities(player, box,
                    en -> en instanceof LivingEntity && en != target && en.isAlive())) {
                LivingEntity le = (LivingEntity) e;
                Vec3d rel = le.getBoundingBox().getCenter().subtract(center);
                double dist = rel.length();
                if (dist > radius) continue;
                double falloff = 1.0 - dist / radius;

                // Direção radial dentro do plano do anel (cima/baixo/lados)
                Vec3d radial = rel.subtract(dir.multiply(rel.dotProduct(dir)));
                radial = radial.lengthSquared() < 1.0E-4 ? new Vec3d(0, 1, 0) : radial.normalize();

                le.damage(world, world.getDamageSources().playerAttack(player), (float) (dmg * falloff));
                le.addVelocity(radial.x * push * falloff,
                               radial.y * push * falloff + 0.2 * falloff,
                               radial.z * push * falloff);
            }
        } finally {
            inShockwave = false;
        }
    }

    /*
     * NOTAS (se der erro ao compilar na 1.21.11):
     * - target.getEntityWorld() pode ser target.getWorld() dependendo do mapping.
     * - ItemTags.SPEARS: se não existir, troque por uma checagem do id do item
     *   (ex.: Registries.ITEM.getId(held.getItem()).getPath().endsWith("_spear")).
     * - le.damage(world, source, amount): na 1.21.2+ o primeiro parâmetro é o ServerWorld.
     * - Registre a classe em "entrypoints" > "main" do fabric.mod.json,
     *   ou chame o conteúdo de onInitialize() a partir do seu inicializador atual.
     */
}
