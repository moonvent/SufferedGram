package dev.tgclient.chats

import dev.tgclient.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChatFolderIconTest {
    @Test
    fun knownFolderNamesUseTheirVectorDrawables() {
        val icons = mapOf(
            "All" to R.drawable.ic_folder_all,
            "Unread" to R.drawable.ic_folder_unread,
            "Unmuted" to R.drawable.ic_folder_unmuted,
            "Bots" to R.drawable.ic_folder_bots,
            "Channels" to R.drawable.ic_folder_channels,
            "Groups" to R.drawable.ic_folder_groups,
            "Private" to R.drawable.ic_folder_private,
            "Custom" to R.drawable.ic_folder_custom,
            "Setup" to R.drawable.ic_folder_setup,
            "Cat" to R.drawable.ic_folder_cat,
            "Crown" to R.drawable.ic_folder_crown,
            "Favorite" to R.drawable.ic_folder_favorite,
            "Flower" to R.drawable.ic_folder_flower,
            "Game" to R.drawable.ic_folder_game,
            "Home" to R.drawable.ic_folder_home,
            "Love" to R.drawable.ic_folder_love,
            "Mask" to R.drawable.ic_folder_mask,
            "Party" to R.drawable.ic_folder_party,
            "Sport" to R.drawable.ic_folder_sport,
            "Study" to R.drawable.ic_folder_study,
            "Trade" to R.drawable.ic_folder_trade,
            "Travel" to R.drawable.ic_folder_travel,
            "Work" to R.drawable.ic_folder_work,
            "Airplane" to R.drawable.ic_folder_airplane,
            "Book" to R.drawable.ic_folder_book,
            "Light" to R.drawable.ic_folder_light,
            "Like" to R.drawable.ic_folder_like,
            "Money" to R.drawable.ic_folder_money,
            "Note" to R.drawable.ic_folder_note,
            "Palette" to R.drawable.ic_folder_palette
        )
        for ((name, drawable) in icons) assertEquals(name, drawable, folderIcon(name))
        assertEquals(folderIcon("All"), ChatListId.Main.builtInFolderIcon())
    }

    @Test
    fun missingAndUnknownNamesHaveNoMappedIcon() {
        for (name in listOf(null, "", "FutureIcon")) assertNull(folderIcon(name))
    }
}
