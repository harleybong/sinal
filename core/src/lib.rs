//! Núcleo do Sinal.
//!
//! Tudo que precisa ser exato mora aqui: cabeçalho WAV PCM de
//! 16 bits, pico e RMS em dBFS a partir do PCM cru, plano de
//! compensação de atraso em quadros, estimativa mediana do
//! pipeline, nomes de sessão com duas faixas separadas,
//! mistura do retorno das duas faixas e comparação de versões
//! para a atualização.
//! Nenhuma função daqui altera o som: o medidor só lê e a
//! compensação só diz quantos quadros aparar ou preencher.

/// Piso do medidor. Silêncio absoluto daria menos infinito em
/// dBFS, então o núcleo devolve este valor e a interface mostra
/// o piso da escala.
pub const DB_FLOOR: f64 = -120.0;

/// Cabeçalho WAV PCM clássico de 44 bytes.
///
/// `data_bytes` pode ser zero na abertura do arquivo temporário e
/// o tamanho real na finalização. Devolve `None` para parâmetros
/// que não formam um WAV válido de 16 bits.
#[allow(clippy::manual_is_multiple_of)]
pub fn wav_header(channels: u16, sample_rate: u32, data_bytes: u64) -> Option<[u8; 44]> {
    if channels == 0 || channels > 8 || sample_rate == 0 {
        return None;
    }
    let bytes_per_sample = 2u32;
    let block_align = u32::from(channels) * bytes_per_sample;
    if data_bytes % u64::from(block_align) != 0 {
        return None;
    }
    let data32 = u32::try_from(data_bytes).ok()?;
    let riff_size = data32.checked_add(36)?;
    let byte_rate = sample_rate.checked_mul(block_align)?;

    let mut h = [0u8; 44];
    h[0..4].copy_from_slice(b"RIFF");
    h[4..8].copy_from_slice(&riff_size.to_le_bytes());
    h[8..12].copy_from_slice(b"WAVE");
    h[12..16].copy_from_slice(b"fmt ");
    h[16..20].copy_from_slice(&16u32.to_le_bytes());
    h[20..22].copy_from_slice(&1u16.to_le_bytes());
    h[22..24].copy_from_slice(&channels.to_le_bytes());
    h[24..28].copy_from_slice(&sample_rate.to_le_bytes());
    h[28..32].copy_from_slice(&byte_rate.to_le_bytes());
    h[32..34].copy_from_slice(&(block_align as u16).to_le_bytes());
    h[34..36].copy_from_slice(&16u16.to_le_bytes());
    h[36..40].copy_from_slice(b"data");
    h[40..44].copy_from_slice(&data32.to_le_bytes());
    Some(h)
}

/// Leitura do medidor para um bloco de PCM de 16 bits.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Level {
    pub peak_db: f64,
    pub rms_db: f64,
    pub peak_linear: f64,
    pub clipping_samples: u32,
}

fn to_db(linear: f64) -> f64 {
    if linear <= 0.0 {
        DB_FLOOR
    } else {
        (20.0 * linear.log10()).max(DB_FLOOR)
    }
}

/// Pico e RMS em dBFS do bloco, sem ganho e sem normalização.
/// Byte ímpar no fim é ignorado, porque amostra de 16 bits nunca
/// se parte entre blocos no caminho de captura.
#[allow(clippy::chunks_exact_to_as_chunks)]
pub fn analyze_pcm16(pcm: &[u8]) -> Level {
    let samples = pcm.len() / 2;
    if samples == 0 {
        return Level {
            peak_db: DB_FLOOR,
            rms_db: DB_FLOOR,
            peak_linear: 0.0,
            clipping_samples: 0,
        };
    }
    let mut peak = 0f64;
    let mut sum_squares = 0f64;
    let mut clipping = 0u32;
    for pair in pcm.chunks_exact(2) {
        let sample = i16::from_le_bytes([pair[0], pair[1]]);
        if sample == i16::MAX || sample == i16::MIN {
            clipping += 1;
        }
        let value = f64::from(sample) / 32768.0;
        peak = peak.max(value.abs());
        sum_squares += value * value;
    }
    let rms = (sum_squares / samples as f64).sqrt();
    Level {
        peak_db: to_db(peak),
        rms_db: to_db(rms),
        peak_linear: peak,
        clipping_samples: clipping,
    }
}

/// Aplica ganho só numa cópia do PCM, para o retorno de áudio.
///
/// `gain_permille` é o ganho em milésimos: 250 é um quarto do
/// nível, 1000 é o nível original. A saída satura nos limites
/// de 16 bits em vez de dar a volta. O bloco de entrada nunca é
/// alterado, então o WAV e o medidor seguem com o PCM cru.
#[allow(clippy::chunks_exact_to_as_chunks)]
pub fn apply_gain_pcm16(pcm: &[u8], gain_permille: u32) -> Vec<u8> {
    let mut out = Vec::with_capacity(pcm.len() - pcm.len() % 2);
    for pair in pcm.chunks_exact(2) {
        let sample = i32::from(i16::from_le_bytes([pair[0], pair[1]]));
        let scaled = sample * gain_permille as i32 / 1000;
        let clamped = scaled.clamp(i32::from(i16::MIN), i32::from(i16::MAX));
        out.extend_from_slice(&(clamped as i16).to_le_bytes());
    }
    out
}

/// Plano de compensação em quadros para um atraso em
/// milissegundos. Positivo apara o início da faixa, negativo
/// acrescenta silêncio no início, zero não mexe em nada.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Compensation {
    pub trim_frames: u64,
    pub pad_frames: u64,
}

pub fn compensation_plan(delay_ms: i64, sample_rate: u32) -> Compensation {
    if sample_rate == 0 || delay_ms == 0 {
        return Compensation {
            trim_frames: 0,
            pad_frames: 0,
        };
    }
    let frames = (delay_ms.unsigned_abs() * u64::from(sample_rate) + 500) / 1000;
    if delay_ms > 0 {
        Compensation {
            trim_frames: frames,
            pad_frames: 0,
        }
    } else {
        Compensation {
            trim_frames: 0,
            pad_frames: frames,
        }
    }
}

/// Mediana das amostras de atraso do pipeline, em
/// milissegundos. Amostras fora de 0 a 2000 ms são descartadas
/// como leitura inválida do relógio de áudio.
pub fn median_latency_ms(samples: &[f64]) -> Option<f64> {
    let mut valid: Vec<f64> = samples
        .iter()
        .copied()
        .filter(|v| v.is_finite() && *v >= 0.0 && *v <= 2000.0)
        .collect();
    if valid.is_empty() {
        return None;
    }
    valid.sort_by(|a, b| a.partial_cmp(b).unwrap_or(std::cmp::Ordering::Equal));
    let mid = valid.len() / 2;
    if valid.len() % 2 == 1 {
        Some(valid[mid])
    } else {
        Some((valid[mid - 1] + valid[mid]) / 2.0)
    }
}

fn version_parts(version: &str) -> (Vec<u64>, bool) {
    let clean = version.trim().trim_start_matches(['v', 'V']);
    let (numeric, prerelease) = match clean.split_once('-') {
        Some((n, _)) => (n, true),
        None => (clean, false),
    };
    let parts = numeric
        .split('.')
        .map(|p| {
            p.chars()
                .take_while(|c| c.is_ascii_digit())
                .collect::<String>()
                .parse::<u64>()
                .unwrap_or(0)
        })
        .collect();
    (parts, prerelease)
}

/// Compara duas versões no formato X.Y.Z, com pré-lançamento
/// valendo menos que a versão final de mesmo número.
/// Devolve -1, 0 ou 1 conforme `a` seja menor, igual ou maior.
pub fn compare_versions(a: &str, b: &str) -> i32 {
    let (pa, pre_a) = version_parts(a);
    let (pb, pre_b) = version_parts(b);
    let len = pa.len().max(pb.len());
    for i in 0..len {
        let va = pa.get(i).copied().unwrap_or(0);
        let vb = pb.get(i).copied().unwrap_or(0);
        if va != vb {
            return if va < vb { -1 } else { 1 };
        }
    }
    match (pre_a, pre_b) {
        (true, false) => -1,
        (false, true) => 1,
        _ => 0,
    }
}

/// Nome de gravação aceito na biblioteca: só o padrão que o
/// próprio app gera, sem caminho e sem surpresa.
pub fn valid_recording_name(name: &str) -> bool {
    if name.len() < 10 || name.len() > 80 {
        return false;
    }
    if !name.to_ascii_lowercase().ends_with(".wav") {
        return false;
    }
    if name.contains('/') || name.contains('\\') || name.contains("..") {
        return false;
    }
    name.chars()
        .all(|c| c.is_ascii_alphanumeric() || matches!(c, '-' | '_' | '.'))
}

/// Nome do arquivo de uma faixa da sessão.
///
/// Faixa zero é a gravação simples de sempre, sem sufixo de
/// faixa, para a biblioteca antiga continuar igual. Faixas 1 e
/// 2 são a sessão dupla: mesmo carimbo de data e hora, mesmo
/// sufixo de colisão quando houver, e o nome diz a faixa, para
/// os dois WAV separados serem identificáveis como a mesma
/// sessão dentro e fora do app. Carimbo fora do padrão
/// AAAAMMDD-HHMMSS, sufixo 1 ou faixa fora de 0 a 2 devolvem
/// `None`, porque nome de arquivo não se chuta.
pub fn session_file_name(stamp: &str, collision_suffix: u32, track: u8) -> Option<String> {
    let bytes = stamp.as_bytes();
    if bytes.len() != 15 || bytes[8] != b'-' {
        return None;
    }
    if !bytes
        .iter()
        .enumerate()
        .all(|(i, b)| i == 8 || b.is_ascii_digit())
    {
        return None;
    }
    if collision_suffix == 1 || track > 2 {
        return None;
    }
    let mut name = format!("riva-{stamp}");
    if collision_suffix > 1 {
        name.push_str(&format!("-{collision_suffix}"));
    }
    if track > 0 {
        name.push_str(&format!("-faixa{track}"));
    }
    name.push_str(".wav");
    if valid_recording_name(&name) {
        Some(name)
    } else {
        None
    }
}

/// Faixa de um nome de gravação: 1 ou 2 na sessão dupla, 0 na
/// gravação simples ou em nome que não segue o padrão do app.
pub fn recording_track(name: &str) -> u8 {
    let lower = name.to_ascii_lowercase();
    if lower.ends_with("-faixa1.wav") {
        1
    } else if lower.ends_with("-faixa2.wav") {
        2
    } else {
        0
    }
}

/// Chave de agrupamento da sessão na biblioteca.
///
/// As duas faixas da mesma sessão devolvem a mesma chave, sem o
/// sufixo de faixa e sem a extensão. Gravação simples devolve a
/// própria base, então ela nunca agrupa com outra por acidente.
/// Nome fora do padrão aceito devolve `None`.
pub fn session_key(name: &str) -> Option<String> {
    if !valid_recording_name(name) {
        return None;
    }
    let base = name.strip_suffix(".wav").or_else(|| {
        name.to_ascii_lowercase()
            .ends_with(".wav")
            .then(|| &name[..name.len() - 4])
    })?;
    let key = match recording_track(name) {
        1 | 2 => &base[..base.len() - "-faixa1".len()],
        _ => base,
    };
    if key.is_empty() {
        None
    } else {
        Some(key.to_string())
    }
}

fn sample_at(pcm: &[u8], frame: usize, channels: usize, channel: usize) -> i32 {
    let index = (frame * channels + channel) * 2;
    if index + 1 >= pcm.len() {
        return 0;
    }
    i32::from(i16::from_le_bytes([pcm[index], pcm[index + 1]]))
}

/// Mistura as duas faixas só para a cópia ouvida no retorno.
///
/// A saída é sempre estéreo em 44,1 kHz: faixa mono entra nos
/// dois lados, faixa estéreo mantém os lados, e a soma satura
/// nos limites de 16 bits em vez de dar a volta. O ganho vale
/// só para esta cópia. Nenhum bloco de entrada é alterado,
/// então os dois WAV e os dois medidores seguem com o PCM cru
/// de cada aparelho. Bloco vazio de um lado vale silêncio
/// daquele lado, para ouvir uma faixa enquanto a outra ainda
/// está confirmando. Canais fora de 1 ou 2 devolvem vazio.
pub fn mix_return_pcm16(
    first: &[u8],
    first_channels: u16,
    second: &[u8],
    second_channels: u16,
    gain_permille: u32,
) -> Vec<u8> {
    if !(1..=2).contains(&first_channels) || !(1..=2).contains(&second_channels) {
        return Vec::new();
    }
    let first_ch = usize::from(first_channels);
    let second_ch = usize::from(second_channels);
    let first_frames = first.len() / (first_ch * 2);
    let second_frames = second.len() / (second_ch * 2);
    let frames = first_frames.max(second_frames);
    let mut out = Vec::with_capacity(frames * 4);
    for frame in 0..frames {
        for channel in 0..2usize {
            let a = sample_at(first, frame, first_ch, channel.min(first_ch - 1));
            let b = sample_at(second, frame, second_ch, channel.min(second_ch - 1));
            let mixed = (a + b) * gain_permille as i32 / 1000;
            let clamped = mixed.clamp(i32::from(i16::MIN), i32::from(i16::MAX));
            out.extend_from_slice(&(clamped as i16).to_le_bytes());
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    fn pcm(samples: &[i16]) -> Vec<u8> {
        samples.iter().flat_map(|s| s.to_le_bytes()).collect()
    }

    #[test]
    fn cabecalho_mono_44100() {
        let h = wav_header(1, 44100, 88200).expect("cabeçalho válido");
        assert_eq!(&h[0..4], b"RIFF");
        assert_eq!(u32::from_le_bytes(h[4..8].try_into().unwrap()), 88236);
        assert_eq!(&h[8..12], b"WAVE");
        assert_eq!(u16::from_le_bytes(h[22..24].try_into().unwrap()), 1);
        assert_eq!(u32::from_le_bytes(h[24..28].try_into().unwrap()), 44100);
        assert_eq!(u32::from_le_bytes(h[28..32].try_into().unwrap()), 88200);
        assert_eq!(u16::from_le_bytes(h[32..34].try_into().unwrap()), 2);
        assert_eq!(u32::from_le_bytes(h[40..44].try_into().unwrap()), 88200);
    }

    #[test]
    fn cabecalho_estereo_e_finalizacao() {
        let aberto = wav_header(2, 44100, 0).expect("abertura");
        assert_eq!(u32::from_le_bytes(aberto[40..44].try_into().unwrap()), 0);
        let fechado = wav_header(2, 44100, 176400).expect("finalização");
        assert_eq!(u16::from_le_bytes(fechado[22..24].try_into().unwrap()), 2);
        assert_eq!(
            u32::from_le_bytes(fechado[28..32].try_into().unwrap()),
            176400
        );
        assert_eq!(u16::from_le_bytes(fechado[32..34].try_into().unwrap()), 4);
        assert_eq!(
            u32::from_le_bytes(fechado[4..8].try_into().unwrap()),
            176436
        );
    }

    #[test]
    fn cabecalho_recusa_parametro_invalido() {
        assert!(wav_header(0, 44100, 0).is_none());
        assert!(wav_header(2, 0, 0).is_none());
        assert!(wav_header(2, 44100, 3).is_none());
    }

    #[test]
    fn silencio_e_piso_do_medidor() {
        let level = analyze_pcm16(&pcm(&[0, 0, 0, 0]));
        assert_eq!(level.peak_db, DB_FLOOR);
        assert_eq!(level.rms_db, DB_FLOOR);
        assert_eq!(level.clipping_samples, 0);
    }

    #[test]
    fn pico_e_rms_em_dbfs() {
        let level = analyze_pcm16(&pcm(&[16384, -16384, 16384, -16384]));
        assert!((level.peak_db + 6.0206).abs() < 0.001);
        assert!((level.rms_db + 6.0206).abs() < 0.001);
        assert!((level.peak_linear - 0.5).abs() < 0.0001);
    }

    #[test]
    fn clipping_conta_extremos() {
        let level = analyze_pcm16(&pcm(&[i16::MAX, i16::MIN, 100, -100]));
        assert_eq!(level.clipping_samples, 2);
        assert!(level.peak_db <= 0.0 && level.peak_db > -0.001);
    }

    #[test]
    fn ganho_do_retorno_nao_altera_original() {
        let original = pcm(&[16384, -16384, 1000]);
        let copy = apply_gain_pcm16(&original, 250);
        assert_eq!(original, pcm(&[16384, -16384, 1000]));
        assert_eq!(copy, pcm(&[4096, -4096, 250]));
    }

    #[test]
    fn ganho_do_retorno_satura_sem_dar_a_volta() {
        let copy = apply_gain_pcm16(&pcm(&[30000, -30000]), 2000);
        assert_eq!(copy, pcm(&[i16::MAX, i16::MIN]));
        assert_eq!(apply_gain_pcm16(&pcm(&[12345]), 0), pcm(&[0]));
        assert_eq!(
            apply_gain_pcm16(&pcm(&[12345, -12345]), 1000),
            pcm(&[12345, -12345])
        );
    }

    #[test]
    fn compensacao_positiva_apara_e_negativa_preenche() {
        assert_eq!(
            compensation_plan(100, 44100),
            Compensation {
                trim_frames: 4410,
                pad_frames: 0
            }
        );
        assert_eq!(
            compensation_plan(-50, 44100),
            Compensation {
                trim_frames: 0,
                pad_frames: 2205
            }
        );
        assert_eq!(
            compensation_plan(0, 44100),
            Compensation {
                trim_frames: 0,
                pad_frames: 0
            }
        );
        assert_eq!(compensation_plan(1, 44100).trim_frames, 44);
    }

    #[test]
    fn mediana_descarta_leitura_invalida() {
        assert_eq!(
            median_latency_ms(&[10.0, 30.0, 20.0, -5.0, 9000.0]),
            Some(20.0)
        );
        assert_eq!(median_latency_ms(&[10.0, 20.0]), Some(15.0));
        assert_eq!(median_latency_ms(&[]), None);
        assert_eq!(median_latency_ms(&[f64::NAN]), None);
    }

    #[test]
    fn versoes_comparam_numeros_e_pre_lancamento() {
        assert_eq!(compare_versions("0.1.0", "0.1.0"), 0);
        assert_eq!(compare_versions("0.1.0", "0.2.0"), -1);
        assert_eq!(compare_versions("v1.0.0", "0.9.9"), 1);
        assert_eq!(compare_versions("0.2.0-beta", "0.2.0"), -1);
        assert_eq!(compare_versions("0.2.0", "0.2.0-beta"), 1);
        assert_eq!(compare_versions("0.10.0", "0.9.0"), 1);
    }

    #[test]
    fn nome_de_gravacao_valido() {
        assert!(valid_recording_name("sinal-20261219-180000.wav"));
        assert!(valid_recording_name("riva-20261219-180000.wav"));
        assert!(valid_recording_name("sinal-20261219-180000-2.wav"));
        assert!(valid_recording_name("sinal-20261219-180000-faixa2.wav"));
        assert!(!valid_recording_name("../segredo.wav"));
        assert!(!valid_recording_name("pasta/arquivo.wav"));
        assert!(!valid_recording_name("arquivo.mp3"));
        assert!(!valid_recording_name("com espaço.wav"));
    }
    #[test]
    fn nome_de_sessao_simples_e_dupla() {
        assert_eq!(
            session_file_name("20261219-191500", 0, 0).as_deref(),
            Some("riva-20261219-191500.wav")
        );
        assert_eq!(
            session_file_name("20261219-191500", 0, 1).as_deref(),
            Some("riva-20261219-191500-faixa1.wav")
        );
        assert_eq!(
            session_file_name("20261219-191500", 0, 2).as_deref(),
            Some("riva-20261219-191500-faixa2.wav")
        );
        assert_eq!(
            session_file_name("20261219-191500", 3, 2).as_deref(),
            Some("riva-20261219-191500-3-faixa2.wav")
        );
        assert!(session_file_name("19/12/2026", 0, 1).is_none());
        assert!(session_file_name("20261219-191500", 1, 1).is_none());
        assert!(session_file_name("20261219-191500", 0, 3).is_none());
    }

    #[test]
    fn sessao_agrupa_as_duas_faixas() {
        let one = "riva-20261219-191500-faixa1.wav";
        let two = "riva-20261219-191500-faixa2.wav";
        assert_eq!(recording_track(one), 1);
        assert_eq!(recording_track(two), 2);
        assert_eq!(session_key(one), session_key(two));
        assert_eq!(session_key(one).as_deref(), Some("riva-20261219-191500"));
        let simple = "riva-20261219-191500.wav";
        assert_eq!(recording_track(simple), 0);
        assert_eq!(session_key(simple).as_deref(), Some("riva-20261219-191500"));
        assert_ne!(
            session_key("sinal-20261219-191501-faixa1.wav"),
            session_key(one)
        );
        assert!(session_key("../segredo.wav").is_none());
        assert!(session_key("arquivo.mp3").is_none());
    }

    #[test]
    fn mistura_do_retorno_soma_sem_alterar_originais() {
        let first = pcm(&[10000, -10000]);
        let second = pcm(&[5000]);
        let mixed = mix_return_pcm16(&first, 2, &second, 1, 1000);
        assert_eq!(first, pcm(&[10000, -10000]));
        assert_eq!(second, pcm(&[5000]));
        assert_eq!(mixed, pcm(&[15000, -5000]));
    }

    #[test]
    fn mistura_do_retorno_mono_vira_estereo_e_satura() {
        let mixed = mix_return_pcm16(&pcm(&[30000]), 1, &pcm(&[30000]), 1, 1000);
        assert_eq!(mixed, pcm(&[i16::MAX, i16::MAX]));
        let solo = mix_return_pcm16(&pcm(&[8000]), 1, &[], 1, 250);
        assert_eq!(solo, pcm(&[2000, 2000]));
        assert!(mix_return_pcm16(&pcm(&[1]), 3, &pcm(&[1]), 1, 1000).is_empty());
        assert_eq!(mix_return_pcm16(&[], 1, &[], 2, 1000), Vec::<u8>::new());
    }
    #[test]
    fn igualdade_byte_a_byte_wav_e_copia_do_retorno() {
        // Guarda para O3 e O4: qualquer mudança futura na
        // fronteira nativa ou na conta precisa manter estes
        // bytes. Nesta rodada o caminho quente não foi religado,
        // porque a igualdade de ponta a ponta no aparelho não
        // pôde ser provada aqui, e o áudio seco não se arrisca.
        let samples: Vec<i16> = (-32768..=32767).step_by(997).map(|v| v as i16).collect();
        let input = pcm(&samples);
        let original = input.clone();
        for gain in [0u32, 250, 1000, 2000] {
            let copy = apply_gain_pcm16(&input, gain);
            let reference: Vec<u8> = samples
                .iter()
                .flat_map(|s| {
                    let scaled = i32::from(*s) * gain as i32 / 1000;
                    let clamped = scaled.clamp(i32::from(i16::MIN), i32::from(i16::MAX));
                    (clamped as i16).to_le_bytes()
                })
                .collect();
            assert_eq!(copy, reference);
            assert_eq!(input, original);
        }
        let header = wav_header(2, 44100, input.len() as u64).unwrap();
        let mut wav = header.to_vec();
        wav.extend_from_slice(&input);
        assert_eq!(&wav[44..], &original[..]);
        let mixed = mix_return_pcm16(&input, 2, &input, 2, 500);
        assert_eq!(input, original);
        assert_eq!(mixed.len(), input.len());
    }
}
