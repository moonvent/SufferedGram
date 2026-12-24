package dev.tgclient.account

import androidx.compose.runtime.Composable
import dev.tgclient.files.FileRepository
import dev.tgclient.profile.BirthdayScreen
import dev.tgclient.profile.PersonalChannelScreen
import dev.tgclient.profile.PhoneScreen
import dev.tgclient.profile.ProfileRepository
import dev.tgclient.profile.UsernameScreen

/** The pages behind the settings and the profile editor that change something of the account on the server. */
internal enum class AccountPage {
    Username, Phone, Birthday, PersonalChannel, Privacy, AutoDelete, TwoStep, LoginEmail, Blocked, Devices, Premium, Stars
}

@Composable
internal fun AccountPageScreen(
    page: AccountPage, account: AccountControls, profiles: ProfileRepository, files: FileRepository, onBack: () -> Unit
) = when (page) {
    AccountPage.Privacy -> PrivacyScreen(account, profiles, files, onBack)
    AccountPage.AutoDelete -> AutoDeleteScreen(account, profiles, files, onBack)
    AccountPage.TwoStep -> TwoStepScreen(account, onBack)
    AccountPage.LoginEmail -> LoginEmailScreen(account, onBack)
    AccountPage.Blocked -> BlockedScreen(account, profiles, files, onBack)
    AccountPage.Devices -> DevicesScreen(account, onBack)
    AccountPage.Premium -> PremiumScreen(account, onBack)
    AccountPage.Stars -> StarsScreen(account, profiles, onBack)
    else -> ProfileFieldScreen(page, profiles, files, onBack)
}

/** The pages that belong to the profile editor, which also opens outside the settings. */
@Composable
internal fun ProfileFieldScreen(page: AccountPage, profiles: ProfileRepository, files: FileRepository, onBack: () -> Unit) {
    when (page) {
        AccountPage.Username -> UsernameScreen(profiles, onBack)
        AccountPage.Phone -> PhoneScreen(profiles, onBack)
        AccountPage.Birthday -> BirthdayScreen(profiles, onBack)
        AccountPage.PersonalChannel -> PersonalChannelScreen(profiles, files, onBack)
        else -> Unit
    }
}
