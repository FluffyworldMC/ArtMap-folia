package me.Fupery.ArtMap.Easel;

import java.sql.SQLException;
import java.util.Optional;
import java.util.logging.Level;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.MapMeta;

import me.Fupery.ArtMap.ArtMap;
import me.Fupery.ArtMap.api.Config.Lang;
import me.Fupery.ArtMap.IO.MapArt;
import me.Fupery.ArtMap.IO.Database.Map;
import me.Fupery.ArtMap.Recipe.ArtItem;
import me.Fupery.ArtMap.Recipe.ArtMaterial;
import me.Fupery.ArtMap.Utils.ItemUtils;
import me.Fupery.ArtMap.api.Easel.ClickType;
import me.Fupery.ArtMap.api.Exception.ArtMapException;

public final class EaselEvent {
	private final Easel easel;
	private final ClickType click;
	private final Player player;

	public EaselEvent(Easel easel, ClickType click, Player player) {
		this.easel = easel;
		this.click = click;
		this.player = player;
	}

	public void callEvent() {
		if (!player.hasPermission("artmap.artist")) {
			Lang.NO_PERM.send(player);
			return;
		}
		if (easel.isBeingUsed()) {
			Lang.ActionBar.ELSE_USING.send(player);
			easel.playEffect(EaselEffect.USE_DENIED);
			return;
		}
		if (ArtMap.instance().getPreviewManager().endPreview(player))
			return;

		switch (click) {
			case LEFT_CLICK:
				Lang.ActionBar.EASEL_HELP.send(player);
				return;
			case RIGHT_CLICK:
				if (easel.getItem().getType() == Material.FILLED_MAP) {
					// If the easel has a canvas, player rides the easel
					try {
						Optional<Integer> mapId = ItemUtils.getMapID(easel.getItem());
						if(mapId.isPresent()) {
							ArtMap.instance().getArtistHandler().addPlayer(player, easel,
								new Map(mapId.get()),
								EaselPart.getYawOffset(easel.getFacing()));
						} else {
							ArtMap.instance().getLogger().warning("Broken map on easel for player " + player.getName());
							Lang.ERROR_ON_EASEL.send(player);
						}
					} catch (Exception e) {
						ArtMap.instance().getLogger().log(Level.SEVERE, "Failure having player mount the Easel!", e);
					}
					return;
				} else if (easel.getItem().getType() != Material.AIR) {
					// remove items that were added while instance is unloaded etc.
					try {
						easel.removeItem();
					} catch (SQLException | ArtMapException e) {
						ArtMap.instance().getLogger().log(Level.SEVERE, "Unexpected item on Easel!", e);
					}
					return;
				}
				ItemStack itemInHand = player.getInventory().getItemInMainHand();
				ArtMaterial material = ArtMaterial.getCraftItemType(itemInHand);

				if (material == ArtMaterial.CANVAS) {
					// Mount a canvas on the easel
					Map map = null;
					try {
						map = ArtMap.instance().getArtDatabase().createMap();
					} catch (NoSuchFieldException | IllegalAccessException e) {
						player.sendMessage(Lang.GENERIC_ERROR.get());
						ArtMap.instance().getLogger().log(Level.SEVERE, "Error creating map!", e);
					}
				if (map == null) {
					player.sendMessage(Lang.GENERIC_ERROR.get());
					return;
				}
				map.update(player);
				mountCanvas(itemInHand, new Canvas(map,player.getName()));
			} else if (itemInHand.getType() == Material.FILLED_MAP && !ArtItem.isPreviewItem(itemInHand)) {
				placeArtwork(itemInHand.clone());
			} else {
				Lang.ActionBar.NEED_CANVAS.send(player);
				easel.playEffect(EaselEffect.USE_DENIED);
			}
			return;

		case SHIFT_RIGHT_CLICK:
			/*
			if (easel.hasItem()) {
				this.player.sendMessage(Lang.SAVE_ARTWORK.get());
				this.player.sendMessage(Lang.SAVE_ARTWORK_2.get());
				return;
			}*/
			easel.breakEasel();
		}
	}

	private void placeArtwork(ItemStack item) {
		boolean artwork = ArtItem.isArtwork(item);
		boolean unfinished = ArtItem.isUnfinishedArtwork(item);
		int id;
		try {
			Optional<Integer> mapId = ItemUtils.getMapID(item);
			if (mapId.isEmpty() && !artwork) {
				Lang.ActionBar.NEED_CANVAS.send(player);
				easel.playEffect(EaselEffect.USE_DENIED);
				return;
			}
			id = mapId.orElseThrow(() -> new ArtMapException("Artwork does not have a mapview!"));
		} catch (ArtMapException e) {
			player.sendMessage(Lang.EASEL_PLACE_ERROR.get());
			ArtMap.instance().getLogger().log(Level.SEVERE, "Error reading canvas map ID.", e);
			return;
		}

		String artist = unfinished
				? Canvas.parseArtist(((MapMeta) item.getItemMeta()).getLore()).orElse(player.getName())
				: player.getName();
		var scheduler = ArtMap.instance().getScheduler();
		scheduler.ASYNC.run(() -> {
			Optional<MapArt> saved;
			boolean draft;
			try {
				var database = ArtMap.instance().getArtDatabase();
				saved = database.getArtwork(id);
				draft = saved.isEmpty() && (unfinished || database.containsUnsavedArtwork(id));
			} catch (SQLException e) {
				scheduler.SYNC.run(player, () -> player.sendMessage(Lang.EASEL_PLACE_ERROR.get()));
				ArtMap.instance().getLogger().log(Level.SEVERE, "Error looking up canvas.", e);
				return;
			}

			scheduler.SYNC.run(player, () -> {
				if (!item.equals(player.getInventory().getItemInMainHand())
						|| (scheduler.isFolia() && !Bukkit.isOwnedByCurrentRegion(easel.getLocation()))
						|| easel.isBeingUsed() || !easel.getItem().getType().isAir()) {
					return;
				}
				if (draft) {
					mountCanvas(item, new Canvas(id, artist));
					return;
				}
				if (saved.isEmpty() || !artwork) {
					Lang.ActionBar.NEED_CANVAS.send(player);
					easel.playEffect(EaselEffect.USE_DENIED);
					return;
				}

				MapArt art = saved.get();
				if (!player.getUniqueId().equals(art.getArtist()) && !player.hasPermission("artmap.admin")) {
					Lang.ActionBar.NO_EDIT_PERM.send(player);
					easel.playEffect(EaselEffect.USE_DENIED);
					return;
				}
				try {
					mountCanvas(item, new Canvas.CanvasCopy(art.getMap().cloneMap(), art));
				} catch (Exception e) {
					player.sendMessage(Lang.EASEL_PLACE_ERROR.get());
					ArtMap.instance().getLogger().log(Level.SEVERE, "Error placing art on easel for edit!", e);
				}
			});
		});
	}

	private void mountCanvas(ItemStack itemInHand, Canvas canvas) {
		if (!easel.mountCanvas(canvas)) {
			player.sendMessage(Lang.EASEL_PLACE_ERROR.get());
			return;
		}
		ItemStack removed = itemInHand.clone();
		removed.setAmount(1);
		player.getInventory().removeItem(removed);
	}
}
