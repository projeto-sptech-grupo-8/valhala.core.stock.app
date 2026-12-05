package valhalla.core.stock.app.modules.relatorios.service;

import org.springframework.stereotype.Service;
import valhalla.core.stock.app.modules.relatorios.dto.RelatorioLinhas;
import valhalla.core.stock.app.shared.export.ColunaExcel;
import valhalla.core.stock.app.shared.export.ExportadorExcel;
import valhalla.core.stock.app.shared.export.FormatoCelulaExcel;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Exportação dos relatórios gerenciais em planilha Excel (.xlsx). */
@Service
public class RelatorioExportacaoService {

    private static final BigDecimal LIMITE_FALTA_RECORRENTE = BigDecimal.TEN;
    private static final Pattern MARCAS_DIACRITICAS = Pattern.compile("\\p{M}+");

    private static final List<ColunaExcel<RelatorioLinhas.CurvaAbc>> COLUNAS_CURVA_ABC = List.of(
            new ColunaExcel<>("Posição", FormatoCelulaExcel.INTEIRO, RelatorioLinhas.CurvaAbc::posicao),
            new ColunaExcel<>("Produto", FormatoCelulaExcel.TEXTO, item -> textoOuVazio(item.nome())),
            new ColunaExcel<>("Categoria", FormatoCelulaExcel.TEXTO, item -> textoOuVazio(item.categoria())),
            new ColunaExcel<>("Unidades", FormatoCelulaExcel.DECIMAL, RelatorioLinhas.CurvaAbc::quantidade),
            new ColunaExcel<>("Faturamento", FormatoCelulaExcel.MOEDA, item -> arredondar(item.receita())),
            new ColunaExcel<>("% do total", FormatoCelulaExcel.DECIMAL, item -> arredondar(item.percentual())),
            new ColunaExcel<>("% acumulado", FormatoCelulaExcel.DECIMAL, item -> arredondar(item.acumulado())),
            new ColunaExcel<>("Classe", FormatoCelulaExcel.TEXTO, item -> textoOuVazio(item.classe()))
    );

    private static final List<ColunaExcel<RelatorioLinhas.Ruptura>> COLUNAS_RUPTURA = List.of(
            new ColunaExcel<>("Produto", FormatoCelulaExcel.TEXTO, item -> textoOuVazio(item.nome())),
            new ColunaExcel<>("Categoria", FormatoCelulaExcel.TEXTO, item -> textoOuVazio(item.categoria())),
            new ColunaExcel<>("Dias sem estoque", FormatoCelulaExcel.INTEIRO, RelatorioLinhas.Ruptura::dias),
            new ColunaExcel<>("% dos dias", FormatoCelulaExcel.DECIMAL, item -> arredondar(item.percentualDias())),
            new ColunaExcel<>("Ocorrências", FormatoCelulaExcel.INTEIRO, RelatorioLinhas.Ruptura::ocorrencias),
            new ColunaExcel<>("Unidades não vendidas", FormatoCelulaExcel.DECIMAL, RelatorioLinhas.Ruptura::unidadesPerdidas),
            new ColunaExcel<>("Venda perdida", FormatoCelulaExcel.MOEDA, item -> arredondar(item.vendaPerdida())),
            new ColunaExcel<>("Situação", FormatoCelulaExcel.TEXTO, RelatorioExportacaoService::rotuloSituacaoRuptura)
    );

    private final ExportadorExcel exportadorExcel;

    public RelatorioExportacaoService(ExportadorExcel exportadorExcel) {
        this.exportadorExcel = exportadorExcel;
    }

    public byte[] gerarPlanilhaCurvaAbc(List<RelatorioLinhas.CurvaAbc> itens) {
        return gerarPlanilhaCurvaAbc(itens, null, null, null);
    }

    public byte[] gerarPlanilhaCurvaAbc(List<RelatorioLinhas.CurvaAbc> itens, String produto, String categoria, String classe) {
        String buscaProduto = normalizar(produto);
        String buscaCategoria = normalizar(categoria);
        return exportadorExcel.gerarPlanilha("Curva ABC", COLUNAS_CURVA_ABC, itens.stream()
                .filter(item -> normalizar(item.nome()).contains(buscaProduto)
                        && normalizar(item.categoria()).contains(buscaCategoria)
                        && (classe == null || classe.equals(item.classe())))
                .toList());
    }

    public byte[] gerarPlanilhaRuptura(List<RelatorioLinhas.Ruptura> itens) {
        return gerarPlanilhaRuptura(itens, null, null, null);
    }

    public byte[] gerarPlanilhaRuptura(List<RelatorioLinhas.Ruptura> itens, String produto, String categoria, String situacao) {
        String buscaProduto = normalizar(produto);
        String buscaCategoria = normalizar(categoria);
        return exportadorExcel.gerarPlanilha("Falta de Estoque", COLUNAS_RUPTURA, itens.stream()
                .filter(item -> normalizar(item.nome()).contains(buscaProduto)
                        && normalizar(item.categoria()).contains(buscaCategoria)
                        && (situacao == null || situacao.equals(situacaoRuptura(item))))
                .toList());
    }

    private static String rotuloSituacaoRuptura(RelatorioLinhas.Ruptura item) {
        return switch (situacaoRuptura(item)) {
            case "bad" -> "Recorrente";
            case "warn" -> "Pontual";
            default -> "Sem registro";
        };
    }

    private static String situacaoRuptura(RelatorioLinhas.Ruptura item) {
        if (item.percentualDias() != null && item.percentualDias().compareTo(LIMITE_FALTA_RECORRENTE) > 0) {
            return "bad";
        }
        return item.dias() > 0 ? "warn" : "ok";
    }

    private static String normalizar(String texto) {
        return MARCAS_DIACRITICAS.matcher(Normalizer.normalize(textoOuVazio(texto), Normalizer.Form.NFD))
                .replaceAll("").toLowerCase(Locale.forLanguageTag("pt-BR")).strip();
    }

    private static BigDecimal arredondar(BigDecimal valor) {
        return valor == null ? null : valor.setScale(2, RoundingMode.HALF_UP);
    }

    private static String textoOuVazio(String valor) {
        return valor == null ? "" : valor;
    }
}
