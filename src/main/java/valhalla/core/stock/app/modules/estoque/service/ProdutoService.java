package valhalla.core.stock.app.modules.estoque.service;

import jakarta.persistence.EntityNotFoundException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import valhalla.core.stock.app.modules.caixa.fiscal.repository.ItemNotaFiscalRepository;
import valhalla.core.stock.app.modules.caixa.pedido.repository.ItemPedidoRepository;
import valhalla.core.stock.app.modules.caixa.pedido.repository.ReservaEstoqueRepository;
import valhalla.core.stock.app.modules.estoque.dto.ProdutoAtualizacaoRequestDto;
import valhalla.core.stock.app.modules.estoque.dto.ProdutoRequestDto;
import valhalla.core.stock.app.modules.estoque.dto.ProdutoResponseDto;
import valhalla.core.stock.app.modules.estoque.entity.CategoriaEntity;
import valhalla.core.stock.app.modules.estoque.entity.EstoqueEntity;
import valhalla.core.stock.app.modules.estoque.entity.ProdutoEntity;
import valhalla.core.stock.app.modules.estoque.entity.ProdutoTipo;
import valhalla.core.stock.app.modules.estoque.exception.ProdutoPossuiMovimentacoesException;
import valhalla.core.stock.app.modules.estoque.mapper.ProdutoMapper;
import valhalla.core.stock.app.modules.estoque.repository.CategoriaRepository;
import valhalla.core.stock.app.modules.estoque.repository.ComposicaoDrinkRepository;
import valhalla.core.stock.app.modules.estoque.repository.EstoqueRepository;
import valhalla.core.stock.app.modules.estoque.repository.MovimentacaoEstoqueRepository;
import valhalla.core.stock.app.modules.estoque.repository.ProdutoRepository;
import valhalla.core.stock.app.shared.pagination.DirecaoOrdenacao;
import valhalla.core.stock.app.shared.pagination.Paginacao;
import valhalla.core.stock.app.shared.pagination.RespostaPaginadaDto;
import valhalla.core.stock.app.shared.logging.BusinessEventLogger;
import valhalla.core.stock.app.shared.time.FusoHorarioOperacao;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.Set;

@Service
public class ProdutoService {

    static final int LIMITE_REGISTROS_EXPORTACAO = 10_000;
    private static final BigDecimal ZERO = BigDecimal.ZERO;

    private final ProdutoRepository produtoRepository;
    private final CategoriaRepository categoriaRepository;
    private final EstoqueRepository estoqueRepository;
    private final MovimentacaoEstoqueService movimentacaoEstoqueService;
    private final MovimentacaoEstoqueRepository movimentacaoEstoqueRepository;
    private final ComposicaoDrinkRepository composicaoDrinkRepository;
    private final ItemPedidoRepository itemPedidoRepository;
    private final ItemNotaFiscalRepository itemNotaFiscalRepository;
    private final ReservaEstoqueRepository reservaEstoqueRepository;
    private final BusinessEventLogger businessEventLogger;

    public ProdutoService(
            ProdutoRepository produtoRepository,
            CategoriaRepository categoriaRepository,
            EstoqueRepository estoqueRepository,
            MovimentacaoEstoqueService movimentacaoEstoqueService,
            MovimentacaoEstoqueRepository movimentacaoEstoqueRepository,
            ComposicaoDrinkRepository composicaoDrinkRepository,
            ItemPedidoRepository itemPedidoRepository,
            ItemNotaFiscalRepository itemNotaFiscalRepository,
            ReservaEstoqueRepository reservaEstoqueRepository,
            BusinessEventLogger businessEventLogger
    ) {
        this.produtoRepository = produtoRepository;
        this.categoriaRepository = categoriaRepository;
        this.estoqueRepository = estoqueRepository;
        this.movimentacaoEstoqueService = movimentacaoEstoqueService;
        this.movimentacaoEstoqueRepository = movimentacaoEstoqueRepository;
        this.composicaoDrinkRepository = composicaoDrinkRepository;
        this.itemPedidoRepository = itemPedidoRepository;
        this.itemNotaFiscalRepository = itemNotaFiscalRepository;
        this.reservaEstoqueRepository = reservaEstoqueRepository;
        this.businessEventLogger = businessEventLogger;
    }

    @Transactional(readOnly = true)
    @PreAuthorize("""
            @permissionAuthorizationService.hasPermission(
                'VISUALIZAR_ESTOQUE',
                authentication
            )
            """)
    public RespostaPaginadaDto<ProdutoResponseDto> listarProdutos(
            String busca,
            Integer categoriaId,
            ProdutoTipo tipo,
            Boolean ativo,
            int pagina,
            int tamanho,
            String ordenarPor,
            DirecaoOrdenacao direcao
    ) {
        List<Integer> categoriaIds = categoriaId == null ? null : List.of(categoriaId);
        return listarProdutos(busca, categoriaIds, tipo, ativo, pagina, tamanho, ordenarPor, direcao);
    }

    @Transactional(readOnly = true)
    @PreAuthorize("""
            @permissionAuthorizationService.hasPermission(
                'VISUALIZAR_ESTOQUE',
                authentication
            )
            """)
    public RespostaPaginadaDto<ProdutoResponseDto> listarProdutos(
            String busca,
            List<Integer> categoriaIds,
            ProdutoTipo tipo,
            Boolean ativo,
            int pagina,
            int tamanho,
            String ordenarPor,
            DirecaoOrdenacao direcao
    ) {
        UUID idEstabelecimento = obterIdEstabelecimentoAutenticado();
        Specification<ProdutoEntity> especificacao = criarEspecificacaoProdutos(
                idEstabelecimento, busca, categoriaIds, tipo, ativo, null
        );

        Page<ProdutoEntity> resultado = produtoRepository.findAll(
                especificacao,
                Paginacao.criar(pagina, tamanho, ordenarPor, direcao,
                        Set.of("nome", "sku", "precoVenda", "precoCusto", "criadoEm", "atualizadoEm"))
        );
        List<ProdutoEntity> produtos = resultado.getContent();
        Map<UUID, EstoqueEntity> estoques = estoquesPorProduto(produtos);
        Map<UUID, BigDecimal> saidas = saidasUltimos30Dias(produtos);
        return RespostaPaginadaDto.de(resultado, produto -> ProdutoMapper.paraResposta(
                produto, estoques.get(produto.getId()), saidas.get(produto.getId())));
    }

    @Transactional(readOnly = true)
    @PreAuthorize("@permissionAuthorizationService.hasPermission('CAIXA_VISUALIZAR', authentication)")
    public RespostaPaginadaDto<ProdutoVenda> listarProdutosParaVenda(
            String busca, Integer categoriaId, ProdutoTipo tipo, int pagina, int tamanho
    ) {
        Specification<ProdutoEntity> filtros = criarEspecificacaoProdutos(
                obterIdEstabelecimentoAutenticado(), busca,
                categoriaId == null ? null : List.of(categoriaId), tipo, true, null);
        Page<ProdutoEntity> resultado = produtoRepository.findAll(filtros,
                Paginacao.criar(pagina, tamanho, "nome", DirecaoOrdenacao.ASC, Set.of("nome")));
        Map<UUID, EstoqueEntity> estoques = estoquesPorProduto(resultado.getContent());
        return RespostaPaginadaDto.de(resultado, produto -> {
            EstoqueEntity estoque = estoques.get(produto.getId());
            boolean esgotado = estoque != null && estoque.getQuantidadeAtual().signum() <= 0;
            return new ProdutoVenda(produto.getId(), produto.getSku(), produto.getNome(), produto.getTipo(),
                    produto.getCategoria().getNome(), produto.getPrecoVenda(), esgotado);
        });
    }

    public record ProdutoVenda(UUID id, String sku, String nome, ProdutoTipo tipo, String categoriaNome,
                               BigDecimal precoVenda, boolean estoqueEsgotado) {}

    /** Giro: saídas por venda/consumo nos últimos 30 dias, só para produtos com estoque (padrão). */
    private Map<UUID, BigDecimal> saidasUltimos30Dias(List<ProdutoEntity> produtos) {
        List<UUID> ids = produtos.stream()
                .filter(produto -> produto.getTipo() == ProdutoTipo.PADRAO)
                .map(ProdutoEntity::getId)
                .toList();
        if (ids.isEmpty()) {
            return Map.of();
        }
        Map<UUID, BigDecimal> saidas = new HashMap<>();
        ids.forEach(id -> saidas.put(id, BigDecimal.ZERO));
        movimentacaoEstoqueRepository.somarSaidasPorProduto(ids, FusoHorarioOperacao.agora().minusDays(30))
                .forEach(linha -> saidas.put(linha.getProdutoId(), linha.getQuantidade().max(BigDecimal.ZERO)));
        return saidas;
    }

    @Transactional(readOnly = true)
    @PreAuthorize("""
            @permissionAuthorizationService.hasPermission(
                'VISUALIZAR_ESTOQUE',
                authentication
            )
            """)
    public List<ProdutoResponseDto> listarProdutosParaExportacao(
            String busca,
            List<Integer> categoriaIds,
            ProdutoTipo tipo,
            Boolean ativo,
            List<UUID> ids,
            String ordenarPor,
            DirecaoOrdenacao direcao
    ) {
        UUID idEstabelecimento = obterIdEstabelecimentoAutenticado();
        Specification<ProdutoEntity> especificacao = criarEspecificacaoProdutos(
                idEstabelecimento, busca, categoriaIds, tipo, ativo, ids
        );
        Pageable paginacaoOrdenacao = Paginacao.criar(
                0, 100, ordenarPor, direcao,
                Set.of("nome", "sku", "precoVenda", "precoCusto", "criadoEm", "atualizadoEm")
        );
        Page<ProdutoEntity> resultado = produtoRepository.findAll(
                especificacao,
                PageRequest.of(0, LIMITE_REGISTROS_EXPORTACAO + 1, paginacaoOrdenacao.getSort())
        );
        List<ProdutoEntity> produtos = resultado.getContent();
        if (resultado.getTotalElements() > LIMITE_REGISTROS_EXPORTACAO || produtos.size() > LIMITE_REGISTROS_EXPORTACAO) {
            throw new IllegalArgumentException(
                    "A exportação excede o limite máximo de " + LIMITE_REGISTROS_EXPORTACAO
                            + " registros. Refine os filtros antes de exportar."
            );
        }
        Map<UUID, EstoqueEntity> estoques = estoquesPorProduto(produtos);
        return produtos.stream()
                .map(produto -> ProdutoMapper.paraResposta(produto, estoques.get(produto.getId())))
                .toList();
    }

    private Specification<ProdutoEntity> criarEspecificacaoProdutos(
            UUID idEstabelecimento,
            String busca,
            List<Integer> categoriaIds,
            ProdutoTipo tipo,
            Boolean ativo,
            List<UUID> ids
    ) {
        Specification<ProdutoEntity> especificacao = (root, query, builder) ->
                builder.equal(root.get("estabelecimentoId"), idEstabelecimento);
        String buscaNormalizada = normalizarBusca(busca);

        if (buscaNormalizada != null) {
            especificacao = especificacao.and((root, query, builder) -> builder.or(
                    builder.like(builder.lower(root.get("nome")), "%" + buscaNormalizada + "%"),
                    builder.like(builder.lower(root.get("sku")), "%" + buscaNormalizada + "%")
            ));
        }
        if (categoriaIds != null && !categoriaIds.isEmpty()) {
            especificacao = especificacao.and((root, query, builder) ->
                    root.get("categoria").get("id").in(categoriaIds));
        }
        if (tipo != null) {
            especificacao = especificacao.and((root, query, builder) -> builder.equal(root.get("tipo"), tipo));
        }
        if (ativo != null) {
            especificacao = especificacao.and((root, query, builder) -> builder.equal(root.get("ativo"), ativo));
        }
        if (ids != null && !ids.isEmpty()) {
            especificacao = especificacao.and((root, query, builder) -> root.get("id").in(ids));
        }
        return especificacao;
    }

    @Transactional(readOnly = true)
    @PreAuthorize("""
            @permissionAuthorizationService.hasPermission(
                'VISUALIZAR_ESTOQUE',
                authentication
            )
            """)
    public ProdutoResponseDto buscarProduto(UUID idProduto) {
        ProdutoEntity produto = buscarProdutoDoEstabelecimentoAtual(idProduto);
        EstoqueEntity estoque = estoqueRepository.findByProdutoId(produto.getId()).orElse(null);
        return ProdutoMapper.paraResposta(produto, estoque, saidasUltimos30Dias(List.of(produto)).get(produto.getId()));
    }

    @Transactional
    @PreAuthorize("""
            @permissionAuthorizationService.hasPermission(
                'GERENCIAR_ESTOQUE',
                authentication
            )
            """)
    public ProdutoResponseDto criarProduto(ProdutoRequestDto dto) {
        ProdutoTipo tipo = dto.tipo() == null ? ProdutoTipo.PADRAO : dto.tipo();
        boolean isFardo = Boolean.TRUE.equals(dto.fardo());
        String lote = normalizarOpcional(dto.lote());
        validarCamposEspecificosDoTipo(tipo, Boolean.TRUE.equals(dto.fracionado()),
                dto.volumeEmbalagemMl(), dto.estoqueMinimo(), dto.quantidadeInicial(),
                isFardo, dto.unidadesPorFardo(), Boolean.TRUE.equals(dto.quantidadeInicialEmFardos()),
                lote, dto.validade());

        UUID idEstabelecimento = obterIdEstabelecimentoAutenticado();
        ProdutoEntity produto = new ProdutoEntity();
        produto.setEstabelecimentoId(idEstabelecimento);
        produto.setCategoria(buscarCategoriaAtivaDoEstabelecimento(dto.categoriaId(), idEstabelecimento));
        produto.setSku(gerarSku(idEstabelecimento));
        produto.setNome(normalizarObrigatorio(dto.nome(), "O nome do produto não pode ficar vazio"));
        produto.setTipo(tipo);
        produto.setUnidadeMedida(normalizarObrigatorio(dto.unidadeMedida(), "A unidade de medida não pode ficar vazia"));
        produto.setPrecoCusto(dto.precoCusto() == null ? ZERO : dto.precoCusto());
        produto.setPrecoVenda(dto.precoVenda());
        produto.setFracionado(Boolean.TRUE.equals(dto.fracionado()));
        produto.setVolumeEmbalagemMl(dto.volumeEmbalagemMl());
        produto.setFardo(isFardo);
        produto.setUnidadesPorFardo(isFardo ? dto.unidadesPorFardo() : null);
        produto.setAtivo(true);

        ProdutoEntity produtoSalvo = produtoRepository.saveAndFlush(produto);
        BigDecimal quantidadeInicialBase = converterQuantidadeInicial(
                dto.quantidadeInicial(),
                Boolean.TRUE.equals(dto.quantidadeInicialEmFardos()),
                dto.unidadesPorFardo(),
                produtoSalvo.isFracionado(),
                produtoSalvo.getVolumeEmbalagemMl()
        );
        EstoqueEntity estoque = tipo == ProdutoTipo.PADRAO
                ? criarEstoqueInicial(produtoSalvo, quantidadeInicialBase, dto.estoqueMinimo())
                : null;
        if (estoque != null) {
            movimentacaoEstoqueService.registrarEntradaInicial(
                    estoque, estoque.getQuantidadeAtual(), lote, dto.validade()
            );
        }

        businessEventLogger.success("stock.product.created", "product", produtoSalvo.getId());
        return ProdutoMapper.paraResposta(produtoSalvo, estoque, lote, dto.validade());
    }

    @Transactional
    @PreAuthorize("""
            @permissionAuthorizationService.hasPermission(
                'GERENCIAR_ESTOQUE',
                authentication
            )
            """)
    public ProdutoResponseDto atualizarProduto(UUID idProduto, ProdutoAtualizacaoRequestDto dto) {
        ProdutoEntity produto = buscarProdutoDoEstabelecimentoAtual(idProduto);
        if (Boolean.FALSE.equals(dto.ativo()) && produto.isAtivo()) {
            validarPodeInativar(produto);
        }
        validarAlteracaoDeFracionamento(produto, dto);
        validarAlteracaoDeFardo(produto, dto);
        if (dto.volumeEmbalagemMl() != null) {
            validarVolumeParaTipo(produto.getTipo(), dto.volumeEmbalagemMl());
        }

        CategoriaEntity categoria = dto.categoriaId() == null
                ? null
                : buscarCategoriaAtivaDoEstabelecimento(dto.categoriaId(), produto.getEstabelecimentoId());
        ProdutoMapper.aplicarAtualizacao(produto, dto, categoria);

        EstoqueEntity estoque = dto.estoqueMinimo() != null
                ? estoqueRepository.findByProdutoIdForUpdate(produto.getId()).orElse(null)
                : estoqueRepository.findByProdutoId(produto.getId()).orElse(null);
        atualizarEstoqueMinimo(dto.estoqueMinimo(), produto.getTipo(), estoque);

        ProdutoEntity produtoSalvo = produtoRepository.saveAndFlush(produto);
        businessEventLogger.success("stock.product.updated", "product", produtoSalvo.getId());
        return ProdutoMapper.paraResposta(produtoSalvo, estoque);
    }

    @Transactional
    @PreAuthorize("""
            @permissionAuthorizationService.hasPermission(
                'GERENCIAR_ESTOQUE',
                authentication
            )
            """)
    public void excluirProduto(UUID idProduto) {
        ProdutoEntity produto = buscarProdutoDoEstabelecimentoAtual(idProduto);
        if (!produto.isAtivo()) {
            return;
        }
        validarPodeInativar(produto);

        produto.setAtivo(false);
        produtoRepository.saveAndFlush(produto);
        businessEventLogger.success("stock.product.inactivated", "product", idProduto);
    }

    private void validarPodeInativar(ProdutoEntity produto) {
        UUID id = produto.getId();
        if (movimentacaoEstoqueRepository.existsByEstoqueProdutoId(id)
                || movimentacaoEstoqueRepository.existsByOrigemDrinkId(id)) {
            throw new ProdutoPossuiMovimentacoesException(
                    "Produto não pode ser inativado porque possui movimentações de estoque registradas"
            );
        }
        if (itemPedidoRepository.existsByProdutoId(id)
                || itemNotaFiscalRepository.existsByProdutoId(id)
                || reservaEstoqueRepository.existsByProdutoIdOrOrigemDrinkId(id, id)) {
            throw new ProdutoPossuiMovimentacoesException(
                    "Produto não pode ser inativado porque possui histórico de pedidos, notas fiscais ou reservas"
            );
        }
        if (composicaoDrinkRepository.existsByProdutoId(id)) {
            throw new ProdutoPossuiMovimentacoesException(
                    "Produto não pode ser inativado porque é utilizado como ingrediente em receita de drink"
            );
        }
        if (estoqueRepository.findByProdutoIdForUpdate(id)
                .filter(ProdutoService::temSaldoPositivo)
                .isPresent()) {
            throw new ProdutoPossuiMovimentacoesException(
                    "Produto não pode ser inativado porque possui saldo em estoque"
            );
        }
    }

    private static boolean temSaldoPositivo(EstoqueEntity estoque) {
        boolean saldoAtualPositivo = estoque.getQuantidadeAtual() != null
                && estoque.getQuantidadeAtual().signum() > 0;
        boolean reservadoPositivo = estoque.getQuantidadeReservada() != null
                && estoque.getQuantidadeReservada().signum() > 0;
        return saldoAtualPositivo || reservadoPositivo;
    }

    private EstoqueEntity criarEstoqueInicial(
            ProdutoEntity produto,
            BigDecimal quantidadeInicial,
            BigDecimal estoqueMinimo
    ) {
        EstoqueEntity estoque = new EstoqueEntity();
        estoque.setProduto(produto);
        estoque.setQuantidadeAtual(quantidadeInicial == null ? ZERO : quantidadeInicial);
        estoque.setQuantidadeReservada(ZERO);
        estoque.setEstoqueMinimo(estoqueMinimo);
        return estoqueRepository.saveAndFlush(estoque);
    }

    private ProdutoEntity buscarProdutoDoEstabelecimentoAtual(UUID idProduto) {
        UUID idEstabelecimento = obterIdEstabelecimentoAutenticado();
        ProdutoEntity produto = produtoRepository.findById(idProduto)
                .orElseThrow(() -> new EntityNotFoundException("Produto não encontrado"));

        if (!produto.getEstabelecimentoId().equals(idEstabelecimento)) {
            throw new AccessDeniedException("Acesso negado");
        }
        return produto;
    }

    private CategoriaEntity buscarCategoriaAtivaDoEstabelecimento(
            Integer idCategoria,
            UUID idEstabelecimento
    ) {
        CategoriaEntity categoria = categoriaRepository.findById(idCategoria)
                .orElseThrow(() -> new EntityNotFoundException("Categoria não encontrada"));

        if (!categoria.getEstabelecimentoId().equals(idEstabelecimento)) {
            throw new AccessDeniedException("Acesso negado");
        }
        if (!categoria.isAtivo()) {
            throw new IllegalArgumentException("A categoria informada está inativa");
        }
        return categoria;
    }

    private Map<UUID, EstoqueEntity> estoquesPorProduto(Collection<ProdutoEntity> produtos) {
        if (produtos.isEmpty()) {
            return Map.of();
        }

        List<UUID> idsProdutos = produtos.stream().map(ProdutoEntity::getId).toList();
        Map<UUID, EstoqueEntity> resultado = new HashMap<>();
        estoqueRepository.findAllByProdutoIdIn(idsProdutos)
                .forEach(estoque -> resultado.put(estoque.getProduto().getId(), estoque));
        return resultado;
    }

    private String gerarSku(UUID idEstabelecimento) {
        for (int tentativa = 0; tentativa < 10; tentativa++) {
            String sku = "PRD-" + UUID.randomUUID().toString()
                    .replace("-", "")
                    .substring(0, 8)
                    .toUpperCase(Locale.ROOT);
            if (!produtoRepository.existsByEstabelecimentoIdAndSku(idEstabelecimento, sku)) {
                return sku;
            }
        }
        throw new IllegalStateException("Não foi possível gerar um SKU único para o produto");
    }

    private void validarCamposEspecificosDoTipo(
            ProdutoTipo tipo,
            boolean fracionado,
            BigDecimal volumeEmbalagemMl,
            BigDecimal estoqueMinimo,
            BigDecimal quantidadeInicial,
            boolean fardo,
            Integer unidadesPorFardo,
            boolean quantidadeInicialEmFardos,
            String lote,
            LocalDate validade
    ) {
        if (tipo != ProdutoTipo.DRINK) {
            if (fracionado && volumeEmbalagemMl == null) {
                throw new IllegalArgumentException(
                        "Produto fracionado deve informar o volume da embalagem em mililitros"
                );
            }
            if (!fardo && unidadesPorFardo != null) {
                throw new IllegalArgumentException(
                        "Unidades por fardo só pode ser informado quando fardo estiver ativo"
                );
            }
            if (fardo && (unidadesPorFardo == null || unidadesPorFardo < 2)) {
                throw new IllegalArgumentException(
                        "Um fardo deve possuir ao menos 2 unidades"
                );
            }
            if (quantidadeInicialEmFardos && !fardo) {
                throw new IllegalArgumentException(
                        "Quantidade inicial em fardos exige que o produto possua configuração de fardo"
                );
            }
            return;
        }
        if (fracionado || volumeEmbalagemMl != null || estoqueMinimo != null || quantidadeInicial != null
                || fardo || unidadesPorFardo != null || quantidadeInicialEmFardos
                || lote != null || validade != null) {
            throw new IllegalArgumentException(
                    "Drink não possui estoque próprio; informe esses dados nos produtos ingredientes"
            );
        }
    }

    private BigDecimal converterQuantidadeInicial(
            BigDecimal quantidadeInicial,
            boolean emFardos,
            Integer unidadesPorFardo,
            boolean fracionado,
            BigDecimal volumeEmbalagemMl
    ) {
        if (quantidadeInicial == null || !emFardos) {
            return quantidadeInicial;
        }
        BigDecimal unidades = quantidadeInicial.multiply(BigDecimal.valueOf(unidadesPorFardo));
        if (fracionado && volumeEmbalagemMl != null) {
            return unidades.multiply(volumeEmbalagemMl);
        }
        return unidades;
    }

    private void validarAlteracaoDeFardo(
            ProdutoEntity produto,
            ProdutoAtualizacaoRequestDto dto
    ) {
        if (dto.fardo() == null && dto.unidadesPorFardo() == null) {
            return;
        }
        if (produto.getTipo() == ProdutoTipo.DRINK) {
            throw new IllegalArgumentException("Drink não possui configuração de fardo");
        }
        boolean seraFardo = dto.fardo() == null ? produto.isFardo() : dto.fardo();
        if (!seraFardo && dto.unidadesPorFardo() != null) {
            throw new IllegalArgumentException(
                    "Unidades por fardo só pode ser informado quando fardo estiver ativo"
            );
        }
        Integer unidadesFinais = dto.unidadesPorFardo() != null
                ? dto.unidadesPorFardo()
                : (seraFardo ? produto.getUnidadesPorFardo() : null);
        if (seraFardo && (unidadesFinais == null || unidadesFinais < 2)) {
            throw new IllegalArgumentException("Um fardo deve possuir ao menos 2 unidades");
        }
    }

    private void validarVolumeParaTipo(ProdutoTipo tipo, BigDecimal volumeEmbalagemMl) {
        if (tipo == ProdutoTipo.DRINK && volumeEmbalagemMl != null) {
            throw new IllegalArgumentException("Volume de embalagem é aplicável apenas a produto padrão");
        }
    }

    private void validarAlteracaoDeFracionamento(
            ProdutoEntity produto,
            ProdutoAtualizacaoRequestDto dto
    ) {
        boolean alteraFracionado = dto.fracionado() != null && dto.fracionado() != produto.isFracionado();
        boolean alteraVolume = dto.volumeEmbalagemMl() != null
                && (produto.getVolumeEmbalagemMl() == null
                || dto.volumeEmbalagemMl().compareTo(produto.getVolumeEmbalagemMl()) != 0);
        if (!alteraFracionado && !alteraVolume) {
            return;
        }
        if (produto.getTipo() == ProdutoTipo.DRINK) {
            throw new IllegalArgumentException("Drink não possui características de fracionamento próprias");
        }
        if (estoqueRepository.findByProdutoId(produto.getId()).isPresent()
                || movimentacaoEstoqueRepository.existsByEstoqueProdutoId(produto.getId())) {
            throw new IllegalArgumentException(
                    "Não é permitido alterar fracionamento ou volume de produto que já possui estoque ou movimentações"
            );
        }
        boolean seraFracionado = dto.fracionado() == null ? produto.isFracionado() : dto.fracionado();
        BigDecimal volumeFinal = dto.volumeEmbalagemMl() == null
                ? produto.getVolumeEmbalagemMl()
                : dto.volumeEmbalagemMl();
        if (seraFracionado && volumeFinal == null) {
            throw new IllegalArgumentException(
                    "Produto fracionado deve informar o volume da embalagem em mililitros"
            );
        }
    }

    private void atualizarEstoqueMinimo(
            BigDecimal estoqueMinimo,
            ProdutoTipo tipoProduto,
            EstoqueEntity estoque
    ) {
        if (estoqueMinimo == null) {
            return;
        }
        if (tipoProduto == ProdutoTipo.DRINK || estoque == null) {
            throw new IllegalArgumentException("Drink não possui estoque mínimo próprio");
        }
        estoque.setEstoqueMinimo(estoqueMinimo);
        estoqueRepository.save(estoque);
    }

    private String normalizarBusca(String busca) {
        if (busca == null || busca.isBlank()) {
            return null;
        }
        return busca.trim().toLowerCase(Locale.ROOT);
    }

    private String normalizarObrigatorio(String valor, String mensagemErro) {
        if (valor == null || valor.isBlank()) {
            throw new IllegalArgumentException(mensagemErro);
        }
        return valor.trim();
    }

    private String normalizarOpcional(String valor) {
        if (valor == null || valor.isBlank()) {
            return null;
        }
        return valor.trim();
    }

    private UUID obterIdEstabelecimentoAutenticado() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (!(authentication instanceof JwtAuthenticationToken token)) {
            throw new AccessDeniedException("Sessão inválida");
        }

        try {
            String idEstabelecimento = token.getToken().getClaimAsString("establishmentId");
            if (idEstabelecimento == null || idEstabelecimento.isBlank()) {
                throw new AccessDeniedException("Sessão inválida");
            }
            return UUID.fromString(idEstabelecimento);
        } catch (IllegalArgumentException excecao) {
            throw new AccessDeniedException("Sessão inválida");
        }
    }
}
