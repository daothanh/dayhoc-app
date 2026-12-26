package vn.dayhoc.app.shell

import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.SavedStateHandle
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import retrofit2.Call
import vn.dayhoc.app.core.auth.AppleAndroidRedeemRequest
import vn.dayhoc.app.core.auth.AppleAndroidRedeemResponse
import vn.dayhoc.app.core.auth.AppleAndroidStartRequest
import vn.dayhoc.app.core.auth.AppleAndroidStartResponse
import vn.dayhoc.app.core.auth.AuthApi
import vn.dayhoc.app.core.auth.AuthRepository
import vn.dayhoc.app.core.auth.GoogleSsoRequest
import vn.dayhoc.app.core.auth.LoginRequest
import vn.dayhoc.app.core.auth.LoginResponse
import vn.dayhoc.app.core.auth.RefreshRequest
import vn.dayhoc.app.core.auth.SendOtpRequest
import vn.dayhoc.app.core.auth.TokenResponse
import vn.dayhoc.app.core.auth.TokenStore
import vn.dayhoc.app.core.auth.Tokens
import vn.dayhoc.app.core.auth.UserDto
import vn.dayhoc.app.core.designsystem.TeachHubTheme
import vn.dayhoc.app.core.session.MembershipsResponse

/** Vùng cuộn dừng sát mép bàn phím, không chừa thêm thanh điều hướng (bàn phím đã phủ thanh này). */
class ImeInsetTest {
    @get:Rule
    val compose = createComposeRule()

    /** Khoảng từ đáy vùng cuộn tới đáy màn. Inset giả, đều tính từ đáy màn, nên không phụ thuộc bàn phím của máy. */
    private fun gapBelow(view: View, nav: Dp, ime: Dp): Float {
        val insets = with(compose.density) {
            WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, nav.roundToPx()))
                .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, ime.roundToPx()))
                .build()
        }
        compose.runOnIdle { ViewCompat.dispatchApplyWindowInsets(view, insets) }
        val bottom = compose.onRoot().getUnclippedBoundsInRoot().bottom
        return (bottom - compose.onNode(hasScrollAction()).getUnclippedBoundsInRoot().bottom).value
    }

    private fun check(screen: @Composable () -> Unit) {
        lateinit var view: View
        compose.setContent {
            view = LocalView.current
            TeachHubTheme { screen() }
        }
        assertEquals(300f, gapBelow(view, nav = 48.dp, ime = 300.dp), 1f)
        assertEquals(48f, gapBelow(view, nav = 48.dp, ime = 0.dp), 1f)
    }

    @Test
    fun dang_nhap() {
        val vm = LoginViewModel(AuthRepository(UnusedAuthApi, NoTokens), SavedStateHandle())
        check { LoginScreen(vm, onLoggedIn = {}) }
    }

    @Test
    fun dang_ky_som_Chu_trung_tam() {
        val vm = CenterWaitlistViewModel(FakeSessionApi(MembershipsResponse(emptyList())))
        check { CenterWaitlistScreen(vm, onBack = {}) }
    }
}

private object NoTokens : TokenStore {
    override val tokens: Tokens? = null
    override suspend fun load(): Tokens? = null
    override suspend fun save(tokens: Tokens) = Unit
    override suspend fun clear() = Unit
}

private object UnusedAuthApi : AuthApi {
    override suspend fun sendOtp(body: SendOtpRequest) = error("không dùng")
    override suspend fun login(body: LoginRequest): LoginResponse = error("không dùng")
    override suspend fun ssoGoogle(body: GoogleSsoRequest): LoginResponse = error("không dùng")
    override suspend fun appleAndroidStart(body: AppleAndroidStartRequest): AppleAndroidStartResponse = error("không dùng")
    override suspend fun appleAndroidRedeem(body: AppleAndroidRedeemRequest): AppleAndroidRedeemResponse = error("không dùng")
    override fun refresh(body: RefreshRequest): Call<TokenResponse> = error("không dùng")
    override suspend fun me(): UserDto = error("không dùng")
    override suspend fun logout() = Unit
}
