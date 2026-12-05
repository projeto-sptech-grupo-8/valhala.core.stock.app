package valhalla.core.stock.app.modules.auth.integration;

import jakarta.servlet.http.Cookie;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.annotation.Transactional;
import valhalla.core.stock.app.modules.accesscontrol.entity.ProfileEntity;
import valhalla.core.stock.app.modules.accesscontrol.entity.FuncionalidadeEntity;
import valhalla.core.stock.app.modules.accesscontrol.entity.PermissionEffect;
import valhalla.core.stock.app.modules.accesscontrol.entity.UserFunctionalityOverrideEntity;
import valhalla.core.stock.app.modules.accesscontrol.repository.ProfileRepository;
import valhalla.core.stock.app.modules.users.entity.UserEntity;
import valhalla.core.stock.app.modules.users.entity.UserStatus;
import valhalla.core.stock.app.modules.establishments.entity.EstablishmentEntity;
import jakarta.persistence.EntityManager;
import valhalla.core.stock.app.modules.users.repository.UserRepository;
import valhalla.core.stock.app.modules.auth.repository.UserSessionRepository;
import valhalla.core.stock.app.modules.auth.security.CsrfTokenStore;

import java.util.UUID;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class AuthenticationIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private ProfileRepository profileRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private UserSessionRepository userSessionRepository;

    @Autowired
    private CsrfTokenStore csrfTokenStore;

    @Autowired
    private EntityManager entityManager;

    private EstablishmentEntity establishment;
    private ProfileEntity gerenteProfile;
    private ProfileEntity atendenteProfile;
    private UserEntity gerenteUser;
    private UserEntity atendenteUser;
    private final Map<String, String> tokensCsrfPorAccessToken = new HashMap<>();

    @BeforeEach
    void setUp() {
        establishment = entityManager.merge(EstablishmentEntity.builder()
                .corporateName("Meraki LTDA").tradeName("Meraki")
                .cnpj("12345678000199").build());
        gerenteProfile = profileRepository.save(ProfileEntity.builder()
                .name("Gerente")
                .description("Pode gerenciar usuários")
                .establishment(establishment)
                .build());
        atendenteProfile = profileRepository.save(ProfileEntity.builder()
                .name("Atendente")
                .description("Operação da adega")
                .establishment(establishment)
                .build());

        gerenteUser = saveUser("gerente@meraki.com", "senha-gerente", gerenteProfile);
        atendenteUser = saveUser("atendente@meraki.com", "senha-atendente", atendenteProfile);
    }

    @Test
    void deveAutenticarUsuarioAtivoEEnviarTokensApenasNosCookies() throws Exception {
        mockMvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginJson("gerente@meraki.com", "senha-gerente")))
                .andExpect(status().isOk())
                .andExpect(cookie().exists("accessToken"))
                .andExpect(cookie().httpOnly("accessToken", true))
                .andExpect(cookie().path("accessToken", "/"))
                .andExpect(cookie().exists("refreshToken"))
                .andExpect(cookie().httpOnly("refreshToken", true))
                .andExpect(cookie().path("refreshToken", "/auth"))
                .andExpect(cookie().exists("XSRF-TOKEN"))
                .andExpect(cookie().httpOnly("XSRF-TOKEN", false))
                .andExpect(cookie().path("XSRF-TOKEN", "/"))
                .andExpect(jsonPath("$.mensagem")
                        .value("Autenticação realizada com sucesso"))
                .andExpect(jsonPath("$.usuario").value(gerenteUser.getName()))
                .andExpect(jsonPath("$.accessToken").doesNotExist())
                .andExpect(jsonPath("$.refreshToken").doesNotExist());

        assertTrue(userSessionRepository.existsById(gerenteUser.getId()));
    }

    @Test
    void deveRenovarETrocarOsTokensPeloRefreshCookie() throws Exception {
        MvcResult loginResult = performLogin(
                "gerente@meraki.com",
                "senha-gerente"
        );
        Cookie oldAccessToken = requireCookie(loginResult, "accessToken");
        Cookie refreshToken = requireCookie(loginResult, "refreshToken");

        MvcResult refreshResult = mockMvc.perform(post("/auth/refresh")
                        .cookie(refreshToken)
                        .with(csrf(oldAccessToken)))
                .andExpect(status().isOk())
                .andExpect(cookie().exists("accessToken"))
                .andExpect(cookie().httpOnly("accessToken", true))
                .andExpect(cookie().exists("refreshToken"))
                .andExpect(cookie().httpOnly("refreshToken", true))
                .andExpect(jsonPath("$.mensagem")
                        .value("Autenticação renovada com sucesso"))
                .andExpect(jsonPath("$.usuario").value(gerenteUser.getName()))
                .andExpect(jsonPath("$.accessToken").doesNotExist())
                .andExpect(jsonPath("$.refreshToken").doesNotExist())
                .andReturn();

        Cookie newRefreshToken = requireCookie(refreshResult, "refreshToken");
        Cookie newAccessToken = requireCookie(refreshResult, "accessToken");
        MvcResult csrfResult = mockMvc.perform(get("/auth/csrf").cookie(newAccessToken))
                .andExpect(status().isOk())
                .andReturn();
        tokensCsrfPorAccessToken.put(newAccessToken.getValue(),
                JsonPath.read(csrfResult.getResponse().getContentAsString(), "$.token"));
        assertNotEquals(refreshToken.getValue(), newRefreshToken.getValue());

        mockMvc.perform(post("/usuario")
                        .cookie(oldAccessToken)
                        .with(csrf(oldAccessToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createUserJson("access-antigo@meraki.com")))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/auth/refresh").cookie(refreshToken).with(csrf(oldAccessToken)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value("Refresh token inválido"));

        mockMvc.perform(post("/usuario")
                        .cookie(newAccessToken)
                        .with(csrf(newAccessToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createUserJson("access-novo@meraki.com")))
                .andExpect(status().isCreated());
    }

    @Test
    void naoDeveRenovarSemRefreshCookie() throws Exception {
        mockMvc.perform(post("/auth/refresh"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message")
                        .value("Refresh token não informado"));
    }

    @Test
    void deveRevogarSessaoELimparCookiesNoLogout() throws Exception {
        MvcResult loginResult = performLogin(
                "gerente@meraki.com",
                "senha-gerente"
        );
        Cookie accessToken = requireCookie(loginResult, "accessToken");
        Cookie refreshToken = requireCookie(loginResult, "refreshToken");
        Cookie csrfToken = requireCookie(loginResult, "XSRF-TOKEN");

        mockMvc.perform(post("/auth/logout")
                        .cookie(accessToken, refreshToken, csrfToken)
                        .with(csrf(accessToken)))
                .andExpect(status().isNoContent())
                .andExpect(cookie().value("accessToken", ""))
                .andExpect(cookie().maxAge("accessToken", 0))
                .andExpect(cookie().value("refreshToken", ""))
                .andExpect(cookie().maxAge("refreshToken", 0))
                .andExpect(cookie().value("XSRF-TOKEN", ""))
                .andExpect(cookie().maxAge("XSRF-TOKEN", 0));

        mockMvc.perform(post("/usuario")
                        .cookie(accessToken)
                        .with(csrf(accessToken))
                        .with(csrf(accessToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createUserJson("apos-logout@meraki.com")))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/auth/refresh").cookie(refreshToken).with(csrf(accessToken)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value("Refresh token inválido"));
    }

    @Test
    void logoutDeveSerIdempotenteSemCookies() throws Exception {
        mockMvc.perform(post("/auth/logout"))
                .andExpect(status().isNoContent())
                .andExpect(cookie().maxAge("accessToken", 0))
                .andExpect(cookie().maxAge("refreshToken", 0));
    }

    @Test
    void logoutDeveRevogarSessaoMesmoSemRefreshCookie() throws Exception {
        MvcResult loginResult = performLogin(
                "gerente@meraki.com",
                "senha-gerente"
        );
        Cookie accessToken = requireCookie(loginResult, "accessToken");
        Cookie refreshToken = requireCookie(loginResult, "refreshToken");

        mockMvc.perform(post("/auth/logout").cookie(accessToken).with(csrf(accessToken)))
                .andExpect(status().isNoContent());

        mockMvc.perform(post("/auth/refresh").cookie(refreshToken).with(csrf(accessToken)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value("Refresh token inválido"));
    }

    @Test
    void novoLoginDeveInvalidarSessaoAnterior() throws Exception {
        MvcResult firstLogin = performLogin(
                "gerente@meraki.com",
                "senha-gerente"
        );
        MvcResult secondLogin = performLogin(
                "gerente@meraki.com",
                "senha-gerente"
        );
        Cookie firstAccess = requireCookie(firstLogin, "accessToken");
        Cookie secondAccess = requireCookie(secondLogin, "accessToken");

        mockMvc.perform(post("/usuario")
                        .cookie(firstAccess)
                        .with(csrf(firstAccess))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createUserJson("primeira-sessao@meraki.com")))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/usuario")
                        .cookie(secondAccess)
                        .with(csrf(secondAccess))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createUserJson("segunda-sessao@meraki.com")))
                .andExpect(status().isCreated());
    }

    @Test
    void naoDeveAceitarAccessTokenComoRefreshToken() throws Exception {
        Cookie accessToken = login("gerente@meraki.com", "senha-gerente");
        Cookie invalidRefreshCookie = new Cookie(
                "refreshToken",
                accessToken.getValue()
        );

        mockMvc.perform(post("/auth/refresh").cookie(invalidRefreshCookie)
                        .with(csrf(accessToken)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value("Refresh token inválido"));
    }

    @Test
    void naoDeveAceitarRefreshTokenComoAccessToken() throws Exception {
        MvcResult loginResult = performLogin(
                "gerente@meraki.com",
                "senha-gerente"
        );
        Cookie refreshToken = requireCookie(loginResult, "refreshToken");
        Cookie invalidAccessCookie = new Cookie(
                "accessToken",
                refreshToken.getValue()
        );

        mockMvc.perform(post("/usuario")
                        .cookie(invalidAccessCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createUserJson("token-invalido@meraki.com")))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.message").value("Token inválido ou expirado"))
                .andExpect(jsonPath("$.fieldErrors").isEmpty());
    }

    @Test
    void naoDeveAutenticarComSenhaInvalida() throws Exception {
        mockMvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginJson("gerente@meraki.com", "senha-incorreta")))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value("E-mail ou senha inválidos"));
    }

    @Test
    void naoDeveAutenticarUsuarioInativo() throws Exception {
        UserEntity inactiveUser = userRepository.save(UserEntity.builder()
                .name("Usuário Inativo")
                .email("inativo@meraki.com")
                .passwordHash(passwordEncoder.encode("senha-inativo"))
                .profile(atendenteProfile)
                .establishment(establishment)
                .status(UserStatus.INATIVO)
                .build());
        userRepository.flush();

        mockMvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginJson(inactiveUser.getEmail(), "senha-inativo")))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value("E-mail ou senha inválidos"));
    }

    @Test
    void naoDeveCadastrarUsuarioSemToken() throws Exception {
        mockMvc.perform(post("/usuario")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createUserJson("sem-token@meraki.com")))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.message").value("Token inválido ou expirado"))
                .andExpect(jsonPath("$.fieldErrors").isEmpty());
    }

    @Test
    void devePermitirPreflightDoFrontendConfigurado() throws Exception {
        mockMvc.perform(options("/usuario")
                        .header("Origin", "http://localhost:5173")
                        .header("Access-Control-Request-Method", "POST")
                        .header("Access-Control-Request-Headers", "content-type"))
                .andExpect(status().isOk())
                .andExpect(header().string(
                        "Access-Control-Allow-Origin",
                        "http://localhost:5173"
                ))
                .andExpect(header().string(
                        "Access-Control-Allow-Credentials",
                        "true"
                ));
    }

    @Test
    void naoDeveAceitarCookieCsrfSemHeaderMesmoComOrigemDoFrontend() throws Exception {
        MvcResult loginResult = performLogin("gerente@meraki.com", "senha-gerente");
        Cookie accessToken = requireCookie(loginResult, "accessToken");
        Cookie csrfToken = requireCookie(loginResult, "XSRF-TOKEN");

        mockMvc.perform(patch("/usuario/{id}", atendenteUser.getId())
                        .cookie(accessToken, csrfToken)
                        .header("Origin", "http://localhost:5173")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"profileName\":\"Gerente\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value("Token CSRF ausente ou inválido"));
    }

    @Test
    void deveFalharFechadoSemCsrfEmMemoriaEPermitirReemissaoViaGetAuthCsrf() throws Exception {
        MvcResult loginResult = performLogin("atendente@meraki.com", "senha-atendente");
        Cookie accessToken = requireCookie(loginResult, "accessToken");
        UUID sessaoId = userSessionRepository.findById(atendenteUser.getId()).orElseThrow().getRefreshJti();

        // Simula perda da memória RAM após restart enquanto sessão permanece ativa no banco
        csrfTokenStore.remover(sessaoId);

        mockMvc.perform(patch("/usuario/me")
                        .cookie(accessToken)
                        .with(csrf(accessToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"phone\":\"11912345678\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value("Token CSRF ausente ou inválido"));

        MvcResult reemissao = mockMvc.perform(get("/auth/csrf").cookie(accessToken))
                .andExpect(status().isOk())
                .andExpect(cookie().exists("XSRF-TOKEN"))
                .andExpect(cookie().httpOnly("XSRF-TOKEN", false))
                .andReturn();
        String novoCsrf = JsonPath.read(reemissao.getResponse().getContentAsString(), "$.token");

        mockMvc.perform(patch("/usuario/me")
                        .cookie(accessToken)
                        .header("X-XSRF-TOKEN", novoCsrf)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"phone\":\"11912345678\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.telefone").value("11912345678"));
    }

    @Test
    void naoDeveAceitarCookieCsrfDeOrigemDiferenteSemHeader() throws Exception {
        MvcResult loginResult = performLogin("gerente@meraki.com", "senha-gerente");
        Cookie accessToken = requireCookie(loginResult, "accessToken");
        Cookie csrfToken = requireCookie(loginResult, "XSRF-TOKEN");

        mockMvc.perform(patch("/usuario/{id}", atendenteUser.getId())
                        .cookie(accessToken, csrfToken)
                        .header("Origin", "https://origem-maliciosa.example")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"profileName\":\"Gerente\"}"))
                .andExpect(status().isForbidden())
                .andExpect(content().string(org.hamcrest.Matchers
                        .containsString("Invalid CORS request")));
    }

    @Test
    void atendenteNaoDeveCadastrarUsuario() throws Exception {
        Cookie accessToken = login("atendente@meraki.com", "senha-atendente");

        mockMvc.perform(post("/usuario")
                        .cookie(accessToken)
                        .with(csrf(accessToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createUserJson("novo@meraki.com")))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.message").value("Acesso negado"))
                .andExpect(jsonPath("$.fieldErrors").isEmpty());
    }

    @Test
    void permissaoDoPerfilDeveAutorizarCadastroDeUsuario() throws Exception {
        FuncionalidadeEntity functionality = entityManager.merge(
                FuncionalidadeEntity.builder().code("USUARIOS_CRIAR")
                        .name("Criar usuários").build());
        atendenteProfile.getFunctionalities().add(functionality);
        profileRepository.saveAndFlush(atendenteProfile);
        Cookie accessToken = login("atendente@meraki.com", "senha-atendente");

        mockMvc.perform(post("/usuario").cookie(accessToken).with(csrf(accessToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createUserJson("permissao-perfil@meraki.com")))
                .andExpect(status().isCreated());
    }

    @Test
    void permissaoDiretaDoUsuarioDeveAutorizarCadastroDeUsuario() throws Exception {
        FuncionalidadeEntity functionality = entityManager.merge(
                FuncionalidadeEntity.builder().code("USUARIOS_CRIAR")
                        .name("Criar usuários").build());
        atendenteUser.getFunctionalityOverrides().add(
                UserFunctionalityOverrideEntity.builder().user(atendenteUser)
                        .functionality(functionality).effect(PermissionEffect.GRANT).build());
        userRepository.saveAndFlush(atendenteUser);
        Cookie accessToken = login("atendente@meraki.com", "senha-atendente");

        mockMvc.perform(post("/usuario").cookie(accessToken).with(csrf(accessToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createUserJson("permissao-direta@meraki.com")))
                .andExpect(status().isCreated());
    }

    @Test
    void deveRetornarMensagemPadronizadaParaSenhaCurtaNoCadastro() throws Exception {
        Cookie accessToken = login("gerente@meraki.com", "senha-gerente");
        String request = """
                {
                  "name": "Novo Usuário",
                  "email": "senha-curta@meraki.com",
                  "password": "curta",
                  "profileName": "Atendente"
                }
                """;

        mockMvc.perform(post("/usuario")
                        .cookie(accessToken)
                        .with(csrf(accessToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(request))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Dados de entrada inválidos"))
                .andExpect(jsonPath("$.fieldErrors.senha")
                        .value("A senha deve ter entre 8 e 72 caracteres"));
    }

    @Test
    void gerenteDeveCadastrarUsuario() throws Exception {
        Cookie accessToken = login("gerente@meraki.com", "senha-gerente");

        mockMvc.perform(post("/usuario")
                        .cookie(accessToken)
                        .with(csrf(accessToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createUserJson("novo@meraki.com")))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", org.hamcrest.Matchers.startsWith("/usuario/")))
                .andExpect(jsonPath("$.email").value("novo@meraki.com"))
                .andExpect(jsonPath("$.nomePerfil").value("Atendente"));
    }

    @Test
    void deveRetornarConflitoAoCadastrarEmailExistente() throws Exception {
        Cookie accessToken = login("gerente@meraki.com", "senha-gerente");

        mockMvc.perform(post("/usuario")
                        .cookie(accessToken)
                        .with(csrf(accessToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createUserJson("atendente@meraki.com")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("Email informado já cadastrado"));
    }

    @Test
    void deveRetornarPerfilNaoEncontrado() throws Exception {
        Cookie accessToken = login("gerente@meraki.com", "senha-gerente");
        String request = """
                {
                  "name": "Novo Usuário",
                  "email": "perfil-inexistente@meraki.com",
                  "password": "senha-novo-usuario",
                  "profileName": "Perfil inexistente"
                }
                """;

        mockMvc.perform(post("/usuario")
                        .cookie(accessToken)
                        .with(csrf(accessToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(request))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message")
                        .value("Perfil não encontrado: Perfil inexistente"));
    }

    @Test
    void gerenteDeveListarUsuariosOrdenadosPorNome() throws Exception {
        Cookie accessToken = login("gerente@meraki.com", "senha-gerente");

        mockMvc.perform(get("/usuario").cookie(accessToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].id")
                        .value(atendenteUser.getId().toString()))
                .andExpect(jsonPath("$[0].email")
                        .value("atendente@meraki.com"))
                .andExpect(jsonPath("$[1].id")
                        .value(gerenteUser.getId().toString()))
                .andExpect(jsonPath("$[1].email")
                        .value("gerente@meraki.com"));
    }

    @Test
    void gerenteDeveBuscarUsuarioPorId() throws Exception {
        Cookie accessToken = login("gerente@meraki.com", "senha-gerente");

        mockMvc.perform(get("/usuario/{id}", atendenteUser.getId())
                        .cookie(accessToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id")
                        .value(atendenteUser.getId().toString()))
                .andExpect(jsonPath("$.email").value("atendente@meraki.com"))
                .andExpect(jsonPath("$.nomePerfil").value("Atendente"));
    }

    @Test
    void gerenteNaoDeveConsultarUsuarioDeOutroEstabelecimento() throws Exception {
        EstablishmentEntity otherEstablishment = entityManager.merge(
                EstablishmentEntity.builder().corporateName("Outra LTDA")
                        .tradeName("Outra").cnpj("98765432000199").build());
        ProfileEntity otherProfile = profileRepository.save(ProfileEntity.builder()
                .name("Gerente").establishment(otherEstablishment).build());
        UserEntity otherUser = userRepository.save(UserEntity.builder()
                .name("Gerente Externo").email("externo@meraki.com")
                .passwordHash(passwordEncoder.encode("senha-externo"))
                .establishment(otherEstablishment).profile(otherProfile)
                .status(UserStatus.ATIVO).build());
        Cookie accessToken = login("gerente@meraki.com", "senha-gerente");

        mockMvc.perform(get("/usuario/{id}", otherUser.getId()).cookie(accessToken))
                .andExpect(status().isForbidden());
    }

    @Test
    void atendenteNaoDeveListarUsuariosMasPodeConsultarPropriaConta()
            throws Exception {
        Cookie accessToken = login("atendente@meraki.com", "senha-atendente");

        mockMvc.perform(get("/usuario").cookie(accessToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value("Acesso negado"));

        mockMvc.perform(get("/usuario/{id}", atendenteUser.getId())
                        .cookie(accessToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(atendenteUser.getId().toString()));
    }

    @Test
    void gerenteDeveReceberNotFoundAoConsultarUsuarioInexistente()
            throws Exception {
        Cookie accessToken = login("gerente@meraki.com", "senha-gerente");

        mockMvc.perform(get("/usuario/{id}", UUID.randomUUID())
                        .cookie(accessToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value("Usuário não encontrado"));
    }

    @Test
    void deveRetornarUsuarioAtualPeloToken() throws Exception {
        Cookie accessToken = login("atendente@meraki.com", "senha-atendente");

        mockMvc.perform(get("/usuario/me").cookie(accessToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(atendenteUser.getId().toString()))
                .andExpect(jsonPath("$.email").value("atendente@meraki.com"))
                .andExpect(jsonPath("$.nomePerfil").value("Atendente"));
    }

    @Test
    void atendenteDeveAtualizarAPropriaConta() throws Exception {
        MvcResult loginResult = performLogin(
                "atendente@meraki.com",
                "senha-atendente"
        );
        Cookie accessToken = requireCookie(loginResult, "accessToken");
        Cookie refreshToken = requireCookie(loginResult, "refreshToken");
        String request = """
                {
                  "name": "Atendente Atualizado",
                  "email": "atendente.novo@meraki.com",
                  "phone": "11999999999",
                  "senhaAtual": "senha-atendente"
                }
                """;

        mockMvc.perform(patch("/usuario/me")
                        .cookie(accessToken)
                        .with(csrf(accessToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(request))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.nome").value("Atendente Atualizado"))
                .andExpect(jsonPath("$.email").value("atendente.novo@meraki.com"))
                .andExpect(jsonPath("$.telefone").value("11999999999"))
                .andExpect(jsonPath("$.atualizadoEm").isNotEmpty());

        // Exige senhaAtual correta na autoedição de senha/e-mail
        mockMvc.perform(patch("/usuario/me")
                        .cookie(accessToken)
                        .with(csrf(accessToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"password\":\"nova-senha-atendente\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Informe a senha atual correta para alterar seu e-mail ou senha"));

        // O token continua identificando o proprietário pelo userId mesmo após trocar o e-mail.
        mockMvc.perform(patch("/usuario/me")
                        .cookie(accessToken)
                        .with(csrf(accessToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"phone\":\"11888888888\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.telefone").value("11888888888"));

        MvcResult secondLogin = performLogin(
                "atendente.novo@meraki.com",
                "senha-atendente"
        );
        Cookie secondAccessToken = requireCookie(secondLogin, "accessToken");
        Cookie secondRefreshToken = requireCookie(secondLogin, "refreshToken");

        mockMvc.perform(patch("/usuario/me")
                        .cookie(secondAccessToken)
                        .with(csrf(secondAccessToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"password\":\"nova-senha-atendente\",\"senhaAtual\":\"senha-atendente\"}"))
                .andExpect(status().isOk());

        mockMvc.perform(patch("/usuario/me")
                        .cookie(accessToken)
                        .with(csrf(accessToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"phone\":\"11777777777\"}"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/auth/refresh").cookie(refreshToken).with(csrf(accessToken)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value("Refresh token inválido"));

        mockMvc.perform(patch("/usuario/me")
                        .cookie(secondAccessToken)
                        .with(csrf(secondAccessToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"phone\":\"11666666666\"}"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/auth/refresh").cookie(secondRefreshToken).with(csrf(secondAccessToken)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value("Refresh token inválido"));

        login("atendente.novo@meraki.com", "nova-senha-atendente");
    }

    @Test
    void atendenteNaoDeveAtualizarContaDeOutroUsuario() throws Exception {
        Cookie accessToken = login("atendente@meraki.com", "senha-atendente");

        mockMvc.perform(patch("/usuario/{id}", gerenteUser.getId())
                        .cookie(accessToken)
                        .with(csrf(accessToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Alteração indevida\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void atendenteNaoDeveAlterarOProprioPerfilOuStatus() throws Exception {
        Cookie accessToken = login("atendente@meraki.com", "senha-atendente");

        mockMvc.perform(patch("/usuario/me")
                        .cookie(accessToken)
                        .with(csrf(accessToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"profileName\":\"Gerente\"}"))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.message").value("Acesso negado"))
                .andExpect(jsonPath("$.fieldErrors").isEmpty());
    }

    @Test
    void gerenteDeveAlterarPerfilEStatusDeOutroUsuario() throws Exception {
        Cookie accessToken = login("gerente@meraki.com", "senha-gerente");
        String request = """
                {
                  "profileName": "Gerente",
                  "active": false
                }
                """;

        mockMvc.perform(patch("/usuario/{id}", atendenteUser.getId())
                        .cookie(accessToken)
                        .with(csrf(accessToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(request))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.nomePerfil").value("Gerente"))
                .andExpect(jsonPath("$.ativo").value(false));
    }

    @Test
    void deveInvalidarTokensQuandoUsuarioForDesativado() throws Exception {
        MvcResult atendenteLogin = performLogin(
                "atendente@meraki.com",
                "senha-atendente"
        );
        Cookie atendenteAccess = requireCookie(atendenteLogin, "accessToken");
        Cookie atendenteRefresh = requireCookie(atendenteLogin, "refreshToken");
        Cookie gerenteAccess = login("gerente@meraki.com", "senha-gerente");

        mockMvc.perform(patch("/usuario/{id}", atendenteUser.getId())
                        .cookie(gerenteAccess)
                        .with(csrf(gerenteAccess))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"active\":false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ativo").value(false));

        mockMvc.perform(patch("/usuario/{id}", atendenteUser.getId())
                        .cookie(atendenteAccess)
                        .with(csrf(atendenteAccess))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"phone\":\"11911111111\"}"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/auth/refresh").cookie(atendenteRefresh).with(csrf(atendenteAccess)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value("Refresh token inválido"));
    }

    @Test
    void naoDevePermitirQueUltimoAdministradorPercaPermissaoDeCriarUsuarios() throws Exception {
        MvcResult gerenteLogin = performLogin(
                "gerente@meraki.com",
                "senha-gerente"
        );
        Cookie oldAccessToken = requireCookie(gerenteLogin, "accessToken");
        Cookie oldRefreshToken = requireCookie(gerenteLogin, "refreshToken");

        mockMvc.perform(patch("/usuario/{id}", gerenteUser.getId())
                        .cookie(oldAccessToken)
                        .with(csrf(oldAccessToken))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"profileName\":\"Atendente\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers
                        .containsString("USUARIOS_CRIAR")));
    }

    @Test
    void gerenteDeveReceberNotFoundParaUsuarioInexistente() throws Exception {
        Cookie accessToken = login("gerente@meraki.com", "senha-gerente");

        mockMvc.perform(patch("/usuario/{id}", UUID.randomUUID())
                        .cookie(accessToken)
                        .with(csrf(accessToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Usuário inexistente\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value("Usuário não encontrado"));
    }

    @Test
    void gerenteDeveExcluirOutroUsuario() throws Exception {
        Cookie accessToken = login("gerente@meraki.com", "senha-gerente");

        mockMvc.perform(delete("/usuario/{id}", atendenteUser.getId())
                        .cookie(accessToken).with(csrf(accessToken)))
                .andExpect(status().isNoContent());

        assertFalse(userRepository.existsById(atendenteUser.getId()));
    }

    @Test
    void atendenteDeveExcluirPropriaConta() throws Exception {
        MvcResult loginResult = performLogin(
                "atendente@meraki.com",
                "senha-atendente"
        );
        Cookie accessToken = requireCookie(loginResult, "accessToken");
        Cookie refreshToken = requireCookie(loginResult, "refreshToken");

        mockMvc.perform(delete("/usuario/me")
                        .cookie(accessToken).with(csrf(accessToken)))
                .andExpect(status().isNoContent());

        assertFalse(userRepository.existsById(atendenteUser.getId()));

        mockMvc.perform(get("/usuario/me").cookie(accessToken))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/auth/refresh").cookie(refreshToken).with(csrf(accessToken)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value("Refresh token inválido"));
    }

    @Test
    void atendenteNaoDeveExcluirOutroUsuario() throws Exception {
        Cookie accessToken = login("atendente@meraki.com", "senha-atendente");

        mockMvc.perform(delete("/usuario/{id}", gerenteUser.getId())
                        .cookie(accessToken).with(csrf(accessToken)))
                .andExpect(status().isForbidden());
    }

    @Test
    void gerenteDeveReceberNotFoundAoExcluirUsuarioInexistente() throws Exception {
        Cookie accessToken = login("gerente@meraki.com", "senha-gerente");

        mockMvc.perform(delete("/usuario/{id}", UUID.randomUUID())
                        .cookie(accessToken).with(csrf(accessToken)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value("Usuário não encontrado"));
    }

    @Test
    void deveRegistrarHistoricoDeLoginFalhaETrocaDeSenha() throws Exception {
        String userAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/130.0.0.0 Safari/537.36";

        mockMvc.perform(post("/auth/login")
                        .header("User-Agent", userAgent)
                        .header("X-Forwarded-For", "198.51.100.200")
                        .with(remoteIp("10.0.0.24"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginJson("atendente@meraki.com", "senha-errada")))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/auth/login")
                        .header("User-Agent", userAgent)
                        .header("X-Forwarded-For", "198.51.100.200")
                        .with(remoteIp("10.0.0.24"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginJson("naoexiste@meraki.com", "qualquer-senha")))
                .andExpect(status().isUnauthorized());

        MvcResult firstLogin = mockMvc.perform(post("/auth/login")
                        .header("User-Agent", userAgent)
                        .header("X-Forwarded-For", "198.51.100.200")
                        .with(remoteIp("10.0.0.24"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginJson("atendente@meraki.com", "senha-atendente")))
                .andExpect(status().isOk())
                .andReturn();
        Cookie firstAccess = requireCookie(firstLogin, "accessToken");
        MvcResult csrfResult = mockMvc.perform(get("/auth/csrf").cookie(firstAccess))
                .andExpect(status().isOk())
                .andReturn();
        tokensCsrfPorAccessToken.put(firstAccess.getValue(),
                JsonPath.read(csrfResult.getResponse().getContentAsString(), "$.token"));

        UserEntity reloadedUser = userRepository.findById(atendenteUser.getId()).orElseThrow();
        assertNotNull(reloadedUser.getLastLoginAt());
        assertEquals(0, reloadedUser.getLoginAttempts());

        mockMvc.perform(patch("/usuario/me")
                        .cookie(firstAccess)
                        .with(csrf(firstAccess))
                        .header("User-Agent", userAgent)
                        .header("X-Forwarded-For", "198.51.100.200")
                        .with(remoteIp("10.0.0.24"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"password\":\"nova-senha-atendente\",\"senhaAtual\":\"senha-atendente\"}"))
                .andExpect(status().isOk());

        Cookie secondAccess = login("atendente@meraki.com", "nova-senha-atendente");

        mockMvc.perform(get("/usuario/me/acessos").cookie(secondAccess))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(4))
                .andExpect(jsonPath("$[0].tipoEvento").value("LOGIN_SUCESSO"))
                .andExpect(jsonPath("$[1].tipoEvento").value("SENHA_ALTERADA"))
                .andExpect(jsonPath("$[1].ipOrigem").value("10.0.0.24"))
                .andExpect(jsonPath("$[1].dispositivo").value("Windows · Chrome"))
                .andExpect(jsonPath("$[2].tipoEvento").value("LOGIN_SUCESSO"))
                .andExpect(jsonPath("$[2].ipOrigem").value("10.0.0.24"))
                .andExpect(jsonPath("$[2].dispositivo").value("Windows · Chrome"))
                .andExpect(jsonPath("$[3].tipoEvento").value("SENHA_INCORRETA"))
                .andExpect(jsonPath("$[3].ipOrigem").value("10.0.0.24"))
                .andExpect(jsonPath("$[3].dispositivo").value("Windows · Chrome"))
                .andExpect(jsonPath("$[3].ocorridoEm").isNotEmpty());

        mockMvc.perform(get("/usuario/me/acessos").param("limite", "2").cookie(secondAccess))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].tipoEvento").value("LOGIN_SUCESSO"))
                .andExpect(jsonPath("$[1].tipoEvento").value("SENHA_ALTERADA"));
    }

    @Test
    void devePaginarAcessosDaContaEmGruposDeCincoDoMaisRecenteAoMaisAntigo() throws Exception {
        mockMvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginJson("atendente@meraki.com", "senha-errada")))
                .andExpect(status().isUnauthorized());
        Cookie access = null;
        for (int i = 0; i < 5; i++) {
            access = login("atendente@meraki.com", "senha-atendente");
        }

        mockMvc.perform(get("/usuario/me/acessos/paginados").cookie(access))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tamanho").value(5))
                .andExpect(jsonPath("$.totalItens").value(6))
                .andExpect(jsonPath("$.totalPaginas").value(2))
                .andExpect(jsonPath("$.itens.length()").value(5))
                .andExpect(jsonPath("$.itens[4].tipoEvento").value("LOGIN_SUCESSO"));

        mockMvc.perform(get("/usuario/me/acessos/paginados").param("pagina", "1").cookie(access))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ultima").value(true))
                .andExpect(jsonPath("$.itens.length()").value(1))
                .andExpect(jsonPath("$.itens[0].tipoEvento").value("SENHA_INCORRETA"));

        mockMvc.perform(get("/usuario/me/acessos/paginados").param("pagina", "-1").cookie(access))
                .andExpect(status().isBadRequest());
    }

    @Test
    void deveBloquearContaAposCincoTentativasIncorretas() throws Exception {
        for (int i = 0; i < 5; i++) {
            mockMvc.perform(post("/auth/login")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(loginJson("atendente@meraki.com", "senha-errada")))
                    .andExpect(status().isUnauthorized());
        }

        UserEntity bloqueado = userRepository.findById(atendenteUser.getId()).orElseThrow();
        assertEquals(5, bloqueado.getLoginAttempts());
        assertNotNull(bloqueado.getLockedUntil());

        mockMvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginJson("atendente@meraki.com", "senha-atendente")))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void usuarioComUsuariosEditarNaoDeveSeAutopromoverOuAlterarGerente() throws Exception {
        FuncionalidadeEntity editar = entityManager.merge(
                FuncionalidadeEntity.builder().code("USUARIOS_EDITAR")
                        .name("Editar usuários").build());
        atendenteProfile.getFunctionalities().add(editar);
        profileRepository.saveAndFlush(atendenteProfile);

        Cookie atendenteAccess = login("atendente@meraki.com", "senha-atendente");

        mockMvc.perform(patch("/usuario/me")
                        .cookie(atendenteAccess)
                        .with(csrf(atendenteAccess))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"profileName\":\"Gerente\"}"))
                .andExpect(status().isForbidden());

        mockMvc.perform(patch("/usuario/{id}", gerenteUser.getId())
                        .cookie(atendenteAccess)
                        .with(csrf(atendenteAccess))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"password\":\"senha-tomada-conta\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void atendenteNaoDeveConsultarHistoricoDeAcessosDeOutroUsuarioMasGerentePode() throws Exception {
        Cookie atendenteAccess = login("atendente@meraki.com", "senha-atendente");
        Cookie gerenteAccess = login("gerente@meraki.com", "senha-gerente");

        mockMvc.perform(get("/usuario/{id}/acessos", gerenteUser.getId()).cookie(atendenteAccess))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value("Acesso negado"));

        mockMvc.perform(get("/usuario/{id}/acessos", atendenteUser.getId()).cookie(atendenteAccess))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].tipoEvento").value("LOGIN_SUCESSO"));

        mockMvc.perform(get("/usuario/{id}/acessos", atendenteUser.getId()).cookie(gerenteAccess))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].tipoEvento").value("LOGIN_SUCESSO"));
    }

    @Test
    void deveRejeitarLimiteInvalidoAoListarAcessos() throws Exception {
        Cookie atendenteAccess = login("atendente@meraki.com", "senha-atendente");

        mockMvc.perform(get("/usuario/me/acessos").param("limite", "0").cookie(atendenteAccess))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("O limite deve estar entre 1 e 50"));

        mockMvc.perform(get("/usuario/me/acessos").param("limite", "51").cookie(atendenteAccess))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("O limite deve estar entre 1 e 50"));
    }

    private UserEntity saveUser(String email, String password, ProfileEntity profile) {
        return userRepository.save(UserEntity.builder()
                .name(profile.getName() + " Meraki")
                .email(email)
                .passwordHash(passwordEncoder.encode(password))
                .profile(profile)
                .establishment(establishment)
                .status(UserStatus.ATIVO)
                .build());
    }

    private Cookie login(String email, String password) throws Exception {
        return requireCookie(performLogin(email, password), "accessToken");
    }

    private MvcResult performLogin(String email, String password) throws Exception {
        MvcResult resultado = mockMvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginJson(email, password)))
                .andExpect(status().isOk())
                .andReturn();
        Cookie accessToken = requireCookie(resultado, "accessToken");
        MvcResult csrfResult = mockMvc.perform(get("/auth/csrf").cookie(accessToken))
                .andExpect(status().isOk())
                .andReturn();
        tokensCsrfPorAccessToken.put(accessToken.getValue(),
                JsonPath.read(csrfResult.getResponse().getContentAsString(), "$.token"));
        return resultado;
    }

    private Cookie requireCookie(MvcResult result, String name) {
        Cookie cookie = result.getResponse().getCookie(name);
        assertNotNull(cookie, "Cookie " + name + " não encontrado na resposta");
        return cookie;
    }

    private RequestPostProcessor csrf(Cookie accessToken) {
        return request -> {
            request.addHeader("X-XSRF-TOKEN", tokensCsrfPorAccessToken.get(accessToken.getValue()));
            return request;
        };
    }

    private RequestPostProcessor remoteIp(String ip) {
        return request -> {
            request.setRemoteAddr(ip);
            return request;
        };
    }

    private String loginJson(String email, String password) {
        return """
                {
                  "email": "%s",
                  "password": "%s"
                }
                """.formatted(email, password);
    }

    private String createUserJson(String email) {
        return """
                {
                  "name": "Novo Usuário",
                  "email": "%s",
                  "phone": "11977777777",
                  "password": "senha-novo-usuario",
                  "profileName": "atendente"
                }
                """.formatted(email);
    }
}
