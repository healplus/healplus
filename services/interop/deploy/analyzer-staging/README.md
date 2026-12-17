# Heal+ no staging local

O staging usa a sessão do Supabase validada pela API clínica Java e executa a segmentação da ferida e dos tecidos em um processo local. Os modelos são experimentais. Use somente a amostra sintética fornecida ou outras imagens sintéticas. As imagens e os resultados da inferência ficam em memória.

## Iniciar

1. Inicie a API clínica Java em `127.0.0.1:5000` com o mesmo projeto Supabase usado no frontend. Consulte o [guia da API Java](../../README.md).
2. Em `apps/heal_plus/web`, rode `npm ci` e `npm run build -- --mode staging`. Configure a URL e a chave **publicável** do Supabase no ambiente e defina `VITE_CLINICAL_API_URL=/api/clinical`. No login da aplicação, use uma conta de teste existente.
3. Exporte os modelos com o script abaixo e inicie o serviço de inferência em `127.0.0.1:5077`.
4. Nesta pasta, rode `npm ci --ignore-scripts`. Com a URL pública do Supabase em `SUPABASE_URL`, rode `npm start`. Abra [Heal Analyzer](http://127.0.0.1:4175/analyzer) ou [Swagger](http://127.0.0.1:4175/swagger/). `STAGING_PORT` permite usar outra porta.

## Modelos locais

O exportador confere os SHA-256 dos dois checkpoints antes de carregar os pesos. Use Python com PyTorch 2.11 e torchvision 0.26. O código da arquitetura de tecidos vem do projeto interno Heal_modelo.

```text
python neural/export_models.py --roi <lraspp_student_best.pt> --tissue <best_tissue_proposal.pt> --architecture-root <Heal_modelo>
python neural/inference.py
python neural/test_inference.py
```

O worker também pode ser iniciado com `docker build -t heal-neural:staging neural` e `docker run --rm --publish 127.0.0.1:5077:5077 --env HEAL_INFERENCE_BIND=0.0.0.0 --mount type=bind,source=<pasta-absoluta-neural>,target=/srv,readonly heal-neural:staging`. Os modelos exportados ficam no volume local.

- **Ferida** — LR-ASPP do experimento interno ImageNet com pseudo-rótulos. O limiar de 0,30 veio do checkpoint. Dice macro de 0,53 no teste exploratório, abaixo do critério técnico.
- **Tecidos** — U-Net de propostas de tecido do experimento `wseg_wsnet_compare`, treinada com pseudo-rótulos. A proporção descreve os pixels da máscara e não estima área física.

O Swagger é gerado a partir dos contratos versionados e valida se todas as rotas dos controllers Java selecionados estão mapeadas. A rota neural é própria do staging e usa NDJSON.
