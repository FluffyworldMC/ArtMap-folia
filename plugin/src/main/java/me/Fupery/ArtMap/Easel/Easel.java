package me.Fupery.ArtMap.Easel;

import java.io.IOException;
import java.lang.ref.WeakReference;
import java.sql.SQLException;
import java.util.Collection;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.Sign;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ItemFrame;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import me.Fupery.ArtMap.ArtMap;
import me.Fupery.ArtMap.Recipe.ArtMaterial;
import me.Fupery.ArtMap.Utils.ChunkLocation;
import me.Fupery.ArtMap.Utils.LocationHelper;
import me.Fupery.ArtMap.api.Exception.ArtMapException;

public class Easel {

    private final Location location;
    private final ChunkLocation chunk;
    private final WeakEntity<ArmorStand> stand = new WeakEntity<>(EaselPart.STAND);
    private final WeakEntity<ItemFrame> frame = new WeakEntity<>(EaselPart.FRAME);
    private final WeakEntity<ArmorStand> seat = new WeakEntity<>(EaselPart.SEAT);
    private final WeakEntity<ArmorStand> marker = new WeakEntity<>(EaselPart.MARKER);
    private final AtomicBoolean spawned;
    private UUID user;

    private Easel(Location location, boolean hasBeenSpawned) {
        this.location = location;
        this.chunk = new ChunkLocation(location.getChunk());
        user = null;
        spawned = new AtomicBoolean(hasBeenSpawned);
    }

    /**
     * Attempts to spawn an easel at the location provided, facing the direction
     * provided.
     *
     * @param location The location where the easel will be spawned.
     * @param facing   The direction the easel will face. Valid directions are
     *                 NORTH, SOUTH, EAST and WEST.
     * @return A reference to the spawned easel if it was spawned successfully, or
     *         null if the area is obstructed.
     */
    public static Easel spawnEasel(Location location, BlockFace facing) {
        Easel easel = new Easel(location, false);
        if (!easel.place(facing)) return null;
        easel.spawned.set(true);
        ArtMap.instance().getEasels().put(location, easel);
        return easel;
    }

    /**
     * Attempts to get an easel from one of its parts.
     *
     * @param partLocation The location of the easel part.
     * @param part         The easel part being used to find an easel.
     * @return A reference to the part's easel, or null if none can be found.
     */
    public static Easel getEasel(Location partLocation, EaselPart part) {
        Location easelLocation = part.getEaselPos(partLocation, EaselPart.getFacing(partLocation.getYaw()));
        return findEaselAt(easelLocation);
    }

    /** Finds an existing fence-style easel from one of its fence blocks. */
    public static Easel getEaselFromBase(Location baseLocation) {
        if (baseLocation == null || baseLocation.getBlock().getType() != Material.OAK_FENCE) return null;
        Location blockLocation = baseLocation.getBlock().getLocation();
        Easel easel = findEaselAt(blockLocation);
        if (easel != null) return easel;
        Location above = blockLocation.clone().add(0, 1, 0);
        return above.getBlock().getType() == Material.OAK_FENCE ? findEaselAt(above) : null;
    }

    private static Easel findEaselAt(Location easelLocation) {
        Easel existing = ArtMap.instance().getEasels().get(easelLocation);
        if (existing != null) return existing;

        Easel easel = new Easel(easelLocation, true);
        if (easel.isPlacedEasel()) {
            ArtMap.instance().getEasels().put(easel.getLocation(), easel);
            return easel;
        }
        return null;
    }

    /**
     * Attempts to find an easel at the location provided.
     *
     * @param location The location at which to check for an easel.
     * @return True if an easel spawned at this location, or false if not.
     */
    public static boolean checkForEasel(Location location) {
        if (new Easel(location, true).isPlacedEasel()) {
            return true;
        }
        if (ArtMap.instance().getEasels().containsKey(location)) {
            ArtMap.instance().getEasels().remove(location);
        }
        return false;
    }

    private boolean place(BlockFace facing) {
        ArmorStand placedStand = stand.spawn(location, facing);
        if (placedStand == null) return false;
        EaselPart.SIGN.spawn(location, facing);
        if (frame.spawn(location, facing) != null) return true;
        placedStand.remove();
        if (hasSign()) location.getBlock().setType(Material.AIR);
        return false;
    }

    private boolean isPlacedEasel() {
        Collection<Entity> entities = getNearbyEntities();
        ItemFrame iFrame = frame.get(entities);
        if (iFrame == null) return false;
        if (hasSign()) return stand.exists(entities);
        if (!hasBaseBlocks()) return false;
        if (EaselPart.EASEL_ID.equals(iFrame.getCustomName())) return true;
        // Fence easels placed before the frame was tagged have an oak slab under the seat.
        if (!hasSeatSlab()) return false;
        // Tag on the frame's own region thread; the caller may be handling a
        // neighbour block on another thread under Folia.
        ArtMap.instance().getScheduler().SYNC.run(iFrame,
                () -> iFrame.setCustomName(EaselPart.EASEL_ID));
        return true;
    }

    private boolean hasSeatSlab() {
        Location slab = EaselPart.getSeatSlabLocation(location, getFacing());
        return slab != null && slab.getBlock().getType() == EaselPart.BASE_MATERIAL;
    }

    private boolean hasBaseBlocks() {
        Location base = EaselPart.getBaseLocation(location);
        if (base == null || location.getBlock().getType() != Material.OAK_FENCE) return false;
        Material baseType = base.getBlock().getType();
        return baseType == Material.OAK_FENCE || baseType == EaselPart.BASE_MATERIAL;
    }

    private boolean hasSign() {
        BlockState state = location.getBlock().getState();
        return (location.getBlock().getType() == ArtMap.instance().getBukkitVersion().getVersion().getWallSign()
                && state instanceof Sign && ((Sign) state).getLine(3).equals(EaselPart.ARBITRARY_SIGN_ID));
    }

    /**
     * Mounts a canvas on the easel, with an id defined by the canvas provided.
     *
     * @param canvas The canvas that will be placed on the easel.
     */
    public boolean mountCanvas(Canvas canvas) {
        ItemFrame itemFrame = frame.get();
        if (!spawned.get() || itemFrame == null || !itemFrame.isValid()) return false;
        try {
            removeItem();
            ItemStack item = canvas.getEaselItem();
            if (item == null || item.getType() != Material.FILLED_MAP) return false;
            itemFrame.setItem(item);
        } catch (Exception e) {
            ArtMap.instance().getLogger().log(Level.SEVERE, "Error placing canvas!", e);
            return false;
        }
        EaselEffect.MOUNT_CANVAS.playEffect(getCentreLocation());
        return true;
    }

    /**
     * Removes the current item mounted on the easel. If the item is an unsaved
     * canvas, an in progress artwork will be dropped at the easel. If the item is an edited
     * artwork, a copy of the original artwork wil be dropped.
     * 
     * @throws SQLException
     * @throws ArtMapException
     */
    public void removeItem() throws SQLException, ArtMapException {
        ItemStack item = getItem().clone();
        //if the item currently on the easel is air we don't need to do anything
        if(item.getType().isAir()) {
            return;
        }
        try {
            Optional<Canvas> canvas = Canvas.getCanvas(item);
            setItem(new ItemStack(Material.AIR));
            //If Canvas has failed to load someting has gone wrong and hand them a fresh canvas back.
            if(canvas.isPresent()) {
                location.getWorld().dropItem(location, canvas.get().getEaselItem());
            } else {
                location.getWorld().dropItem(location,ArtMaterial.CANVAS.getItem());
            }
        } catch (ArtMapException ame) {
            location.getWorld().dropItemNaturally(location, item);
            setItem(new ItemStack(Material.AIR));
            throw new ArtMapException("Something other then ART was on the easel?!", ame);
        }
    }

    /** Breaks the easel, dropping it along with any mounted items. */
    public void breakEasel() {
        if (!spawned.getAndSet(false)) return;
        // End the painter's session before the seat is removed, or they stay in ArtistHandler's map
        // forever with all entity interactions cancelled (#376).
        endUserSession();

        ArtMap.instance().getScheduler().SYNC.run(location, () -> {
            try {
                final Collection<Entity> entities = getNearbyEntities();
                boolean hadBase = hasBaseBlocks();
                Location seatSlab = hadBase ? EaselPart.getSeatSlabLocation(location, getFacing()) : null;
                if (frame.exists(entities)) {
                    removeItem();
                    frame.remove(entities);
                }
                if (hadBase) {
                    location.getBlock().setType(Material.AIR);
                    EaselPart.getBaseLocation(location).getBlock().setType(Material.AIR);
                } else if (hasSign()) {
                    location.getBlock().setType(Material.AIR);
                }
                if (seatSlab != null && seatSlab.getBlock().getType() == EaselPart.BASE_MATERIAL) {
                    seatSlab.getBlock().setType(Material.AIR);
                }
                EaselEffect.BREAK.playEffect(getCentreLocation());
                if (hadBase || stand.remove(entities)) {
                    location.getWorld().dropItemNaturally(location, ArtMaterial.EASEL.getItem());
                }
                ArtMap.instance().getEasels().remove(location);
            } catch (Exception e) {
                ArtMap.instance().getLogger().log(Level.SEVERE,"Error removing easel!",e);
            }
        });
    }

    /**
     * @return The direction this easel is facing.
     */
    public BlockFace getFacing() {
        ItemFrame iFrame = this.frame.get();
        return (iFrame != null) ? iFrame.getFacing() : null;
    }

    /**
     * Plays an effect at the easel.
     *
     * @param interactionType the type of interaction.
     */
    public void playEffect(EaselEffect interactionType) {
        interactionType.playEffect(getCentreLocation());
    }

    private Location getCentreLocation() {
        Location cLoc = this.location.clone();
        BlockFace facing = getFacing();
        return (facing == null) ? location : new LocationHelper(cLoc).centre().shiftTowards(getFacing(), 0.65);
    }

    public Location getLocation() {
        return location;
    }

    public boolean seatUser(Player user) {
        ArmorStand aSeat = this.seat.spawn(location, getFacing());
        ArmorStand aMarker = this.marker.spawn(location, getFacing());

        if (aSeat == null || aMarker == null) return false;
        Location eLoc = user.getEyeLocation();
        EaselEffect.START_RIDING.playEffect(eLoc);
		aSeat.addPassenger(user);
		if (!aSeat.getPassengers().contains(user)) {
			return false;
		}

        this.user = user.getUniqueId();
        return true;
    }

    public boolean isBeingUsed() {
        return getUser() != null;
    }

    private UUID getUser() {
        if (user == null) return null;
        if (!ArtMap.instance().getArtistHandler().containsPlayer(user)) removeUser();
        return user;
    }

    /** Ends the session of whoever is painting here, if anyone; safe when nobody is or they are offline. */
    private void endUserSession() {
        if (user == null) return;
        Player painter = ArtMap.instance().getServer().getPlayer(user);
        if (painter != null) {
            try {
                ArtMap.instance().getArtistHandler().removePlayer(painter);
            } catch (SQLException | IOException e) {
                ArtMap.instance().getLogger().log(Level.SEVERE, "Error ending art session on easel break!", e);
            }
        }
        user = null;
    }

    public void removeUser() {
        Collection<Entity> entities = getNearbyEntities();
        seat.remove(entities);
        marker.remove(entities);
        this.user = null;
        playEffect(EaselEffect.STOP_RIDING);
    }

    private Collection<Entity> getNearbyEntities() {
        return location.getWorld().getNearbyEntities(location, 2, 2, 2);
    }

    /**
     * @return The item currently mounted on the easel, or null if there is none.
     */
    public ItemStack getItem() {
        return (frame.get() != null) ? frame.get().getItem() : new ItemStack(Material.AIR);
    }

    public void setItem(ItemStack itemStack) {
        ItemFrame f = frame.get();
        if (f != null) f.setItem(itemStack);
    }

    /**
     * @return True if an item is currently mounted on the easel.
     */
    public boolean hasItem() {
        return frame.get() != null && frame.get().getItem().getType() != Material.AIR;
    }

    public ChunkLocation getChunk() {
        return chunk;
    }

    class WeakEntity<T extends Entity> {
        private final EaselPart type;
        private WeakReference<T> entityRef;

        WeakEntity(EaselPart type) {
            this.type = type;
            entityRef = new WeakReference<>(null);
        }

        WeakEntity(EaselPart type, T entity) {
            this.type = type;
            this.entityRef = new WeakReference<>(entity);
        }

        T spawn(Location location, BlockFace facing) {
            if (exists(getNearbyEntities())) remove();
            @SuppressWarnings("unchecked")
            T entity = (T) type.spawn(location, facing);
            entityRef = new WeakReference<>(entity);
            return entity;
        }

        boolean remove(Collection<Entity> entities) {
            Entity entity = get(entities);
            if (entity != null && entity.isValid()) entity.remove();
            else return false;
            entityRef = new WeakReference<>(null);
            return true;
        }

        boolean remove() {
            return remove(getNearbyEntities());
        }

        boolean exists(Collection<Entity> entities) {
            return get(entities) != null;
        }

        @SuppressWarnings("unchecked")
        T get(Collection<Entity> entities) {
            T entity = entityRef.get();
            if (entity != null && entity.isValid()) {
                return entity;
            }
            if (entities == null) entities = getNearbyEntities();

            for (Entity e : entities) {
                if (EaselPart.getPartType(e) == type) {
                    BlockFace facing = EaselPart.getFacing(e.getLocation().getYaw());
                    if (type.getEaselPos(e.getLocation(), facing).equals(location)) {
                        entityRef = new WeakReference<>((T) e);
                        return entityRef.get();
                    }
                }
            }
            return null;
        }

        T get() {
            return get(getNearbyEntities());
        }
    }
}
