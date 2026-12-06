package com.example.gojo;

import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.entity.Entity;
import net.minecraft.entity.ItemEntity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.entity.mob.HostileEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.projectile.ProjectileEntity;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;

import java.util.*;

/** Вся логика способностей Годжо. */
public class GojoManager {

    // ===== НАСТРОЙКИ =====
    public static final float MAX_ENERGY = 1000f;
    /** true = Красный и Фиолетовый разрушают блоки. Поставь false, если жалко мир. */
    public static final boolean BREAK_BLOCKS = true;

    // ===== НОМЕРА СПОСОБНОСТЕЙ (совпадают с клавишами на клиенте) =====
    public static final int INFINITY = 0, SIX_EYES = 1, BLUE = 2, RED = 3,
            PURPLE = 4, DOMAIN = 5, TELEPORT = 6, RCT = 7;

    private static final float[] COST     = {0, 0, 100, 150, 400, 700, 50, 120};
    private static final int[]   COOLDOWN = {0, 0, 40, 60, 200, 1200, 40, 100}; // в тиках

    private static final Map<UUID, PlayerData> DATA = new HashMap<>();
    private static final List<Task> TASKS = new ArrayList<>();

    private interface Step { boolean tick(int age); } // true = задача закончена

    private static class Task {
        final Step step;
        int age = 0;
        Task(Step step) { this.step = step; }
    }

    private static class PlayerData {
        float energy = MAX_ENERGY;
        boolean sixEyes = false;
        final long[] cooldownUntil = new long[8];
    }

    private static PlayerData data(ServerPlayerEntity p) {
        return DATA.computeIfAbsent(p.getUuid(), k -> new PlayerData());
    }

    private static boolean hasInfinity(LivingEntity e) {
        return e.hasStatusEffect(ModEffects.INFINITY);
    }

    private static void msg(ServerPlayerEntity p, String s) {
        p.sendMessage(Text.literal(s), true);
    }

    // ===== ВХОД ОТ КЛИЕНТА =====
    public static void use(ServerPlayerEntity p, int action) {
        if (action < 0 || action > 7 || !p.isAlive()) return;
        PlayerData d = data(p);
        ServerWorld w = p.getServerWorld();

        if (action == INFINITY) { toggleInfinity(p, d); return; }
        if (action == SIX_EYES) { toggleSixEyes(p, d); return; }

        long now = w.getTime();
        if (now < d.cooldownUntil[action]) {
            msg(p, "Перезарядка: " + ((d.cooldownUntil[action] - now + 19) / 20) + " с");
            return;
        }
        if (d.energy < COST[action]) {
            msg(p, "Недостаточно проклятой энергии");
            return;
        }

        boolean ok = switch (action) {
            case BLUE -> castBlue(p, w);
            case RED -> castRed(p, w);
            case PURPLE -> castPurple(p, w);
            case DOMAIN -> castDomain(p, w);
            case TELEPORT -> castTeleport(p, w);
            case RCT -> castRct(p, w);
            default -> false;
        };

        if (ok) {
            d.energy -= COST[action];
            d.cooldownUntil[action] = now + COOLDOWN[action];
        }
    }

    // ===== ТИК СЕРВЕРА =====
    public static void tick(MinecraftServer server) {
        Iterator<Task> it = TASKS.iterator();
        while (it.hasNext()) {
            Task t = it.next();
            boolean done;
            try {
                done = t.step.tick(t.age++);
            } catch (Exception ex) {
                ex.printStackTrace();
                done = true;
            }
            if (done) it.remove();
        }

        int ticks = server.getTicks();
        for (ServerPlayerEntity p : server.getPlayerManager().getPlayerList()) {
            if (!p.isAlive()) continue;
            PlayerData d = data(p);
            ServerWorld w = p.getServerWorld();
            boolean inf = hasInfinity(p);

            // Шесть глаз: энергия восстанавливается быстрее, Бесконечность почти бесплатна
            d.energy += d.sixEyes ? 2.5f : 1.0f;
            if (inf) d.energy -= 1.5f;
            d.energy = Math.max(0f, Math.min(MAX_ENERGY, d.energy));

            if (inf && d.energy <= 0f) {
                p.removeStatusEffect(ModEffects.INFINITY);
                inf = false;
                msg(p, "Энергия закончилась: Бесконечность выключена");
            }
            if (inf) pushAway(p, w);
            if (d.sixEyes && ticks % 20 == 0) sixEyesPulse(p, w);

            if (ticks % 4 == 0) {
                ServerPlayNetworking.send(p, new EnergyPayload(d.energy, inf, d.sixEyes));
            }
        }
    }

    // ===== БЕСКОНЕЧНОСТЬ =====
    private static void toggleInfinity(ServerPlayerEntity p, PlayerData d) {
        if (hasInfinity(p)) {
            p.removeStatusEffect(ModEffects.INFINITY);
            msg(p, "Бесконечность выключена");
        } else if (d.energy >= 20f) {
            p.addStatusEffect(new StatusEffectInstance(
                    ModEffects.INFINITY, StatusEffectInstance.INFINITE, 0, false, false, true));
            msg(p, "Бесконечность включена");
        } else {
            msg(p, "Недостаточно проклятой энергии");
        }
    }

    /** Отталкивает снаряды и врагов, которые приближаются слишком близко. */
    private static void pushAway(ServerPlayerEntity p, ServerWorld w) {
        for (Entity e : w.getOtherEntities(p, p.getBoundingBox().expand(3.0))) {
            Vec3d away = e.getPos().subtract(p.getPos());
            Vec3d flat = new Vec3d(away.x, 0, away.z);
            if (flat.lengthSquared() < 1.0E-4) continue;
            flat = flat.normalize();

            if (e instanceof ProjectileEntity) {
                e.setVelocity(flat.multiply(0.5).add(0, 0.05, 0));
                e.velocityModified = true;
            } else if (e instanceof LivingEntity le && !hasInfinity(le) && e.distanceTo(p) < 2.2f) {
                e.addVelocity(flat.x * 0.25, 0.05, flat.z * 0.25);
                e.velocityModified = true;
            }
        }
    }

    // ===== ШЕСТЬ ГЛАЗ =====
    private static void toggleSixEyes(ServerPlayerEntity p, PlayerData d) {
        d.sixEyes = !d.sixEyes;
        if (d.sixEyes) {
            msg(p, "Шесть глаз: активны");
        } else {
            p.removeStatusEffect(StatusEffects.NIGHT_VISION);
            msg(p, "Шесть глаз: выключены");
        }
    }

    private static void sixEyesPulse(ServerPlayerEntity p, ServerWorld w) {
        p.addStatusEffect(new StatusEffectInstance(StatusEffects.NIGHT_VISION, 600, 0, false, false));
        for (HostileEntity mob : w.getEntitiesByClass(HostileEntity.class, p.getBoundingBox().expand(32), x -> true)) {
            mob.addStatusEffect(new StatusEffectInstance(StatusEffects.GLOWING, 60, 0, false, false));
        }
    }

    // ===== ЛАЗУРЬ «АО» (синий) — притягивает =====
    private static boolean castBlue(ServerPlayerEntity p, ServerWorld w) {
        HitResult hit = p.raycast(8, 1f, false);
        Vec3d center = hit.getPos().add(0, 0.3, 0);

        TASKS.add(new Task(age -> {
            w.spawnParticles(ParticleTypes.SOUL_FIRE_FLAME, center.x, center.y, center.z, 14, 0.4, 0.4, 0.4, 0.03);
            w.spawnParticles(ParticleTypes.GLOW, center.x, center.y, center.z, 4, 0.6, 0.6, 0.6, 0.02);

            for (Entity e : w.getOtherEntities(p, new Box(center, center).expand(7))) {
                if (!(e instanceof LivingEntity) && !(e instanceof ItemEntity)) continue;
                if (e instanceof LivingEntity le0 && hasInfinity(le0)) continue;

                Vec3d pull = center.subtract(e.getPos());
                double dist = pull.length();
                if (dist < 0.5) continue;

                e.setVelocity(e.getVelocity().multiply(0.6).add(pull.normalize().multiply(0.35)));
                e.velocityModified = true;
                e.fallDistance = 0;

                if (age % 10 == 0 && dist < 2.5 && e instanceof LivingEntity le) {
                    le.damage(w.getDamageSources().playerAttack(p), 4f);
                }
            }
            return age >= 80; // ~4 секунды
        }));
        return true;
    }

    // ===== КРАСНЫЙ «АКУ» — отталкивает и взрывает =====
    private static boolean castRed(ServerPlayerEntity p, ServerWorld w) {
        Vec3d dir = p.getRotationVec(1f);
        Vec3d[] pos = { p.getEyePos().add(dir.multiply(1.5)) };

        TASKS.add(new Task(age -> {
            for (int i = 0; i < 2; i++) {
                Vec3d next = pos[0].add(dir.multiply(0.75));
                BlockPos bp = BlockPos.ofFloored(next);
                boolean hitBlock = !w.getBlockState(bp).getCollisionShape(w, bp).isEmpty();
                boolean hitEntity = !w.getOtherEntities(p, new Box(next, next).expand(1.0),
                        x -> x instanceof LivingEntity).isEmpty();
                pos[0] = next;

                w.spawnParticles(ParticleTypes.FLAME, next.x, next.y, next.z, 10, 0.25, 0.25, 0.25, 0.02);
                w.spawnParticles(ParticleTypes.LAVA, next.x, next.y, next.z, 2, 0.2, 0.2, 0.2, 0.0);

                if (hitBlock || hitEntity || age > 60) {
                    redBlast(p, w, next);
                    return true;
                }
            }
            return false;
        }));
        return true;
    }

    private static void redBlast(ServerPlayerEntity p, ServerWorld w, Vec3d c) {
        // Иммунитет кастера к собственному взрыву
        p.addStatusEffect(new StatusEffectInstance(StatusEffects.RESISTANCE, 10, 4, false, false, false));

        w.spawnParticles(ParticleTypes.EXPLOSION_EMITTER, c.x, c.y, c.z, 1, 0, 0, 0, 0);
        w.createExplosion(null, c.x, c.y, c.z, 3.0f,
                BREAK_BLOCKS ? World.ExplosionSourceType.TNT : World.ExplosionSourceType.NONE);

        for (Entity e : w.getOtherEntities(p, new Box(c, c).expand(6))) {
            if (!(e instanceof LivingEntity le)) continue;
            Vec3d away = e.getPos().subtract(c);
            away = new Vec3d(away.x, 0, away.z);
            away = away.lengthSquared() < 1.0E-4 ? new Vec3d(0, 0, 0) : away.normalize();
            le.damage(w.getDamageSources().playerAttack(p), 14f);
            le.setVelocity(away.x * 2.0, 0.6, away.z * 2.0);
            le.velocityModified = true;
        }
    }

    // ===== ФИОЛЕТОВЫЙ «МУРАСАКИ» — заряд, потом луч =====
    private static boolean castPurple(ServerPlayerEntity p, ServerWorld w) {
        Vec3d[] origin = new Vec3d[1];
        Vec3d[] dir = new Vec3d[1];
        Set<Entity> already = new HashSet<>();

        TASKS.add(new Task(age -> {
            if (!p.isAlive() || p.isRemoved()) return true;

            // Фаза 1: синий и красный сходятся перед игроком
            if (age < 40) {
                Vec3d look = p.getRotationVec(1f);
                Vec3d right = look.crossProduct(new Vec3d(0, 1, 0)).normalize();
                Vec3d base = p.getEyePos().add(look.multiply(2.5));
                double spread = 1.5 * (1.0 - age / 40.0);
                Vec3d blue = base.add(right.multiply(-spread));
                Vec3d red = base.add(right.multiply(spread));

                w.spawnParticles(ParticleTypes.SOUL_FIRE_FLAME, blue.x, blue.y, blue.z, 6, 0.15, 0.15, 0.15, 0.02);
                w.spawnParticles(ParticleTypes.FLAME, red.x, red.y, red.z, 6, 0.15, 0.15, 0.15, 0.02);
                if (age == 39) {
                    origin[0] = p.getEyePos();
                    dir[0] = look;
                }
                return false;
            }

            // Фаза 2: луч летит вперёд, стирая всё на пути
            int step = age - 40;
            for (int i = 0; i < 3; i++) {
                double dist = 2 + step * 3 + i;
                if (dist > 64) return true;

                Vec3d c = origin[0].add(dir[0].multiply(dist));
                w.spawnParticles(ParticleTypes.WITCH, c.x, c.y, c.z, 20, 1.2, 1.2, 1.2, 0.05);
                w.spawnParticles(ParticleTypes.PORTAL, c.x, c.y, c.z, 20, 1.5, 1.5, 1.5, 0.5);

                for (LivingEntity e : w.getEntitiesByClass(LivingEntity.class, new Box(c, c).expand(4), x -> x != p)) {
                    if (already.add(e)) {
                        e.damage(w.getDamageSources().playerAttack(p), 60f);
                    }
                }
                if (BREAK_BLOCKS) carve(w, c, 3);
            }
            return false;
        }));
        return true;
    }

    private static void carve(ServerWorld w, Vec3d c, int r) {
        BlockPos center = BlockPos.ofFloored(c);
        for (int x = -r; x <= r; x++) {
            for (int y = -r; y <= r; y++) {
                for (int z = -r; z <= r; z++) {
                    if (x * x + y * y + z * z > r * r) continue;
                    BlockPos bp = center.add(x, y, z);
                    BlockState st = w.getBlockState(bp);
                    if (st.isAir() || st.getHardness(w, bp) < 0) continue; // бедрок и т.п. не трогаем
                    w.setBlockState(bp, Blocks.AIR.getDefaultState(), Block.NOTIFY_ALL);
                }
            }
        }
    }

    // ===== БЕСПРЕДЕЛЬНАЯ ПУСТОТА (расширение домена) =====
    private static boolean castDomain(ServerPlayerEntity p, ServerWorld w) {
        Vec3d c = p.getPos().add(0, 1, 0);
        double radius = 14;

        TASKS.add(new Task(age -> {
            if (age % 10 == 0) {
                for (LivingEntity e : w.getEntitiesByClass(LivingEntity.class, new Box(c, c).expand(radius),
                        x -> x != p && x.squaredDistanceTo(c) <= radius * radius)) {
                    e.addStatusEffect(new StatusEffectInstance(StatusEffects.SLOWNESS, 30, 9, false, false));
                    e.addStatusEffect(new StatusEffectInstance(StatusEffects.WEAKNESS, 30, 9, false, false));
                    e.addStatusEffect(new StatusEffectInstance(StatusEffects.MINING_FATIGUE, 30, 9, false, false));
                    e.addStatusEffect(new StatusEffectInstance(StatusEffects.BLINDNESS, 30, 0, false, false));
                }
            }
            // Оболочка домена из частиц
            for (int i = 0; i < 40; i++) {
                double u = w.random.nextDouble() * 2 - 1;
                double th = w.random.nextDouble() * Math.PI * 2;
                double s = Math.sqrt(1 - u * u);
                Vec3d pt = c.add(radius * s * Math.cos(th), radius * u, radius * s * Math.sin(th));
                w.spawnParticles(ParticleTypes.END_ROD, pt.x, pt.y, pt.z, 1, 0, 0, 0, 0);
            }
            return age >= 200; // 10 секунд
        }));
        return true;
    }

    // ===== ТЕЛЕПОРТ =====
    private static boolean castTeleport(ServerPlayerEntity p, ServerWorld w) {
        Vec3d dir = p.getRotationVec(1f);
        HitResult hit = p.raycast(30, 1f, false);
        double max = hit.getPos().distanceTo(p.getEyePos());

        for (double dist = max; dist >= 1.5; dist -= 0.5) {
            Vec3d off = dir.multiply(dist);
            Box box = p.getBoundingBox().offset(off);
            if (w.isSpaceEmpty(p, box)) {
                w.spawnParticles(ParticleTypes.PORTAL, p.getX(), p.getY() + 1, p.getZ(), 40, 0.4, 0.8, 0.4, 0.3);
                p.requestTeleport(p.getX() + off.x, p.getY() + off.y, p.getZ() + off.z);
                p.fallDistance = 0;
                w.spawnParticles(ParticleTypes.PORTAL, p.getX(), p.getY() + 1, p.getZ(), 40, 0.4, 0.8, 0.4, 0.3);
                return true;
            }
        }
        msg(p, "Некуда телепортироваться");
        return false;
    }

    // ===== ОБРАТНАЯ ПРОКЛЯТАЯ ТЕХНИКА (лечение) =====
    private static boolean castRct(ServerPlayerEntity p, ServerWorld w) {
        if (p.getHealth() >= p.getMaxHealth()) {
            msg(p, "Здоровье и так полное");
            return false;
        }
        p.heal(10f);
        p.removeStatusEffect(StatusEffects.POISON);
        p.removeStatusEffect(StatusEffects.WITHER);
        p.addStatusEffect(new StatusEffectInstance(StatusEffects.REGENERATION, 100, 1, false, true));
        w.spawnParticles(ParticleTypes.HAPPY_VILLAGER, p.getX(), p.getY() + 1, p.getZ(), 25, 0.5, 0.8, 0.5, 0.1);
        return true;
    }
}
