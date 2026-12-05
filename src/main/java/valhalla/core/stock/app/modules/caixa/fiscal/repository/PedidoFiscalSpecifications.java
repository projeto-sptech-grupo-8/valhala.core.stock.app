package valhalla.core.stock.app.modules.caixa.fiscal.repository;

import org.springframework.data.jpa.domain.Specification;
import valhalla.core.stock.app.modules.caixa.fiscal.entity.NotaFiscalEntity;
import valhalla.core.stock.app.modules.caixa.fiscal.enums.StatusNotaFiscal;
import valhalla.core.stock.app.modules.caixa.pedido.entity.PedidoEntity;
import valhalla.core.stock.app.modules.caixa.pedido.enums.StatusPedidoCaixa;

import java.math.BigDecimal;
import java.util.UUID;

public final class PedidoFiscalSpecifications {
    private PedidoFiscalSpecifications() {}

    public static Specification<PedidoEntity> nfcePendente() {
        return (root, query, builder) -> {
            var autorizada = query.subquery(UUID.class);
            var nota = autorizada.from(NotaFiscalEntity.class);
            autorizada.select(nota.get("pedidoId")).where(
                    builder.equal(nota.get("pedidoId"), root.get("id")),
                    builder.equal(nota.get("status"), StatusNotaFiscal.AUTORIZADA));
            return builder.and(
                    builder.equal(root.get("status"), StatusPedidoCaixa.CONCLUIDO),
                    builder.greaterThan(root.<BigDecimal>get("total"), BigDecimal.ZERO),
                    builder.not(builder.exists(autorizada)));
        };
    }
}
