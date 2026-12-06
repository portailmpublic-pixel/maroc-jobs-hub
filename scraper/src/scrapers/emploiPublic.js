// Concours officiels — source unique : https://www.emploi-public.ma/ar/
// On lit la liste arabe « قائمة المباريات », on parcourt toutes les pages
// utiles, puis on ne garde que les annonces ENCORE OUVERTES (date limite >=
// aujourd'hui). Les fiches sont enrichies depuis la page détail arabe.
const cheerio = require('cheerio');
const { fetchHtml, clean, toAbsolute } = require('../utils');

const BASE = 'https://www.emploi-public.ma';
// /ar/قائمة-المباريات (percent-encoded pour rester stable partout)
const LIST = `${BASE}/ar/%D9%82%D8%A7%D8%A6%D9%85%D8%A9-%D8%A7%D9%84%D9%85%D8%A8%D8%A7%D8%B1%D9%8A%D8%A7%D8%AA`;
const MAX_PAGES = 12;

// Mois utilisés par le portail (arabe marocain + variantes).
const AR_MONTHS = {
  'يناير': 1, 'فبراير': 2, 'مارس': 3,
  'أبريل': 4, 'ابريل': 4, 'أفريل': 4, 'افريل': 4,
  'ماي': 5, 'مايو': 5,
  'يونيو': 6, 'يونيه': 6,
  'يوليوز': 7, 'يوليو': 7,
  'غشت': 8, 'أغسطس': 8, 'اغسطس': 8,
  'شتنبر': 9, 'سبتمبر': 9,
  'أكتوبر': 10, 'اكتوبر': 10,
  'نونبر': 11, 'نوفمبر': 11,
  'دجنبر': 12, 'ديسمبر': 12,
};

function todayISO() {
  const t = new Date();
  return `${t.getFullYear()}-${String(t.getMonth() + 1).padStart(2, '0')}-${String(t.getDate()).padStart(2, '0')}`;
}

function sleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

function parseArabicDate(text) {
  if (!text) return null;
  const s = String(text).replace(/[\u0610-\u061A\u064B-\u065F\u0670\u06D6-\u06ED]/g, ' ');
  const m = s.match(/(\d{1,2})\s+([\u0600-\u06FF]+)\s+(\d{4})/);
  if (!m) return null;
  const month = AR_MONTHS[m[2]];
  if (!month) return null;
  return `${m[3]}-${String(month).padStart(2, '0')}-${String(m[1]).padStart(2, '0')}`;
}

async function getHtml(url, tries = 3) {
  let last;
  for (let i = 0; i < tries; i += 1) {
    try {
      return await fetchHtml(url, {
        timeout: 30000,
        headers: {
          'accept-language': 'ar,fr;q=0.8,en;q=0.6',
          referer: LIST,
        },
      });
    } catch (e) {
      last = e;
      if (i < tries - 1) await sleep(800 * (i + 1));
    }
  }
  throw last;
}

function cardUuid(href) {
  return (String(href || '').match(/([a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12})/i) || [])[1] || '';
}

function cityFrom(text) {
  const s = clean(text);
  const m = s.match(/(?:إقليم|اقليم|عمالة|جهة|جماعة|مدينة|بلدية|إدارة)\s+([\u0600-\u06FF][\u0600-\u06FF\s'’\-]{1,40})/);
  if (m) return clean(m[1]).replace(/\s+/g, ' ').slice(0, 40);
  return 'المغرب';
}

function parseCard($, el) {
  const $a = $(el);
  const href = $a.attr('href') || '';
  const uuid = cardUuid(href);
  if (!uuid) return null;
  const title = clean($a.find('.card-title').text());
  if (!title) return null;
  const org = clean($a.find('.card-text').text());
  const type = clean($a.find('.card-type').text());
  const footer = clean($a.find('.card-footer').text());
  const postsM = footer.match(/(\d+)\s*(?:منصب|مناصب)/);
  const deadlineM = footer.match(/آخر أجل[^:]*:\s*([0-9]{1,2}\s+[\u0600-\u06FF]+\s+[0-9]{4})/);
  const concoursM = footer.match(/تاريخ إجراء المباراة\s*:?\s*([0-9]{1,2}\s+[\u0600-\u06FF]+\s+[0-9]{4})/);
  return {
    uuid,
    url: toAbsolute(href, BASE),
    title,
    org,
    type,
    posts: postsM ? parseInt(postsM[1], 10) : 1,
    deadline: parseArabicDate(deadlineM && deadlineM[1]),
    concoursDate: parseArabicDate(concoursM && concoursM[1]),
    publishedDate: null,
    grade: '',
    specialty: '',
    code: '',
    documents: [],
    city: cityFrom(title),
  };
}

function readDetailValue($, label) {
  let found = '';
  $('h3.h4').each((_, h) => {
    const lab = clean($(h).find('span').first().text());
    if (!lab || !lab.includes(label)) return;
    const full = clean($(h).text());
    const value = clean(full.replace(lab, '')).replace(/^[\s:：-]+/, '');
    if (value) found = value;
  });
  return found;
}

function readInfoList($) {
  const infos = {};
  let box = $('h2.h3').filter((_, h) => clean($(h).text()).includes('معلومات عن المباراة')).first().parent();
  if (!box.length) box = $('.s-content-box.full').first();
  box.find('li').each((_, li) => {
    const label = clean($(li).find('span').first().text()).replace(/[\s:：]+$/g, '');
    if (!label) return;
    const values = $(li).find('strong').map((__, s) => clean($(s).text())).get().filter(Boolean);
    if (values.length) infos[label] = values.join('، ');
  });
  return infos;
}

function readDocuments($) {
  const docs = [];
  const seen = new Set();
  $('a.s-content-box.btn[href], a.btn[href*="%D8%AA%D8%AD%D9%85%D9%8A%D9%84"], a.btn[href*="تحميل"]').each((_, a) => {
    const href = $(a).attr('href') || '';
    if (!href) return;
    const url = toAbsolute(href, BASE);
    if (seen.has(url)) return;
    seen.add(url);
    docs.push({ label: clean($(a).text()) || 'ملف الإعلان', url });
  });
  return docs;
}

async function enrich(item) {
  try {
    const html = await getHtml(item.url, 2);
    const $ = cheerio.load(html);
    const infos = readInfoList($);

    // Le titre de la fiche détaillée est plus précis que la carte (utile pour
    // les cartes « dernières chances » dont le titre est très court).
    const detailTitle = clean($('h1').first().text())
      .replace(/^مباريات التوظيف\s*[:：]\s*/i, '')
      .trim();
    if (detailTitle) item.title = detailTitle;

    item.grade = infos['الدرجة'] || item.grade;
    item.specialty = infos['تخصص'] || infos['التخصص'] || item.specialty;
    const posts = infos['عدد المناصب'];
    if (posts) item.posts = parseInt(String(posts).replace(/[^\d]/g, ''), 10) || item.posts;
    const region = infos['الإقليم'] || infos['الجهة'] || infos['المنطقة'];
    if (region) item.city = clean(String(region).split('(')[0]).slice(0, 60);

    item.org = readDetailValue($, 'الإدارة المنظمة') || item.org;
    item.deadline = parseArabicDate(readDetailValue($, 'آخر أجل لإيداع الترشيحات')) || item.deadline;
    item.concoursDate = parseArabicDate(readDetailValue($, 'تاريخ إجراء المباراة')) || item.concoursDate;
    item.publishedDate = parseArabicDate(readDetailValue($, 'تاريخ النشر')) || item.publishedDate;
    item.code = clean($('.announcement-code').text()).replace(/\s+/g, '') || item.code;
    const docs = readDocuments($);
    if (docs.length) item.documents = docs;
    item.city = item.city || cityFrom(item.title);
  } catch (e) {
    // La fiche liste reste utilisable même si le détail est indisponible.
  }
  return item;
}

function isAnnouncement(item) {
  const t = clean(item.type);
  if (!t) return true;
  if (/الاستدعاء|نتيجة|لائحة|مدعو|ناجح/i.test(t)) return false;
  return /الإعلان|الاعلان|إعلان|اعلان/i.test(t);
}

function buildJob(item) {
  const org = clean(item.org);
  const grade = clean(item.grade);
  const specialty = clean(item.specialty).slice(0, 220);
  const posts = Math.max(1, Number(item.posts) || 1);
  const deadline = item.deadline || null;
  const concoursDate = item.concoursDate || null;
  const publishedDate = item.publishedDate || null;
  const code = clean(item.code);
  const doc = (item.documents || [])[0];
  const requirements = [
    org && `الإدارة المنظمة: ${org}`,
    grade && `الدرجة: ${grade}`,
    specialty && `التخصص: ${specialty}`,
    `عدد المناصب: ${posts}`,
    deadline && `آخر أجل لإيداع الترشيحات: ${deadline}`,
    concoursDate && `تاريخ إجراء المباراة: ${concoursDate}`,
    publishedDate && `تاريخ النشر: ${publishedDate}`,
    code && `رمز المباراة: ${code}`,
    doc && `ملف الإعلان: ${doc.url}`,
  ].filter(Boolean);
  const description = [
    item.title,
    org,
    grade,
    specialty ? `التخصص: ${specialty}` : '',
    `عدد المناصب: ${posts}`,
    deadline ? `آخر أجل: ${deadline}` : '',
    concoursDate ? `تاريخ المباراة: ${concoursDate}` : '',
    code ? `رمز المباراة: ${code}` : '',
  ].filter(Boolean).join(' — ');

  return {
    id: `emploi-public-${item.uuid}`,
    source: 'emploi-public',
    sourceLabel: 'Emploi Public',
    kind: 'concours',
    title: item.title,
    company: org,
    city: item.city || 'المغرب',
    contract: 'Concours',
    sector: 'Secteur public',
    fonction: grade || item.title,
    specialty,
    diploma: '',
    experience: '',
    postsCount: posts,
    description,
    requirements,
    publishedDate,
    deadline,
    concoursDate,
    url: item.url,
    status: 'open',
    announcementType: item.type || '',
    announcementCode: code,
    documents: item.documents || [],
  };
}

async function scrape() {
  const today = todayISO();
  const items = new Map();
  let stalePages = 0;

  for (let page = 1; page <= MAX_PAGES; page += 1) {
    const url = page === 1 ? LIST : `${LIST}?page=${page}`;
    let html;
    try {
      html = await getHtml(url);
    } catch (e) {
      if (page === 1) throw e;
      break;
    }
    const $ = cheerio.load(html);
    const mainCards = $('#listing-switcher a.card').toArray();
    if (!mainCards.length) break;
    // Les 4 cartes « dernières chances » sont répétées sur chaque page :
    // on ne les lit qu'une fois (page 1), puis on déduplique par UUID.
    const extraCards = page === 1 ? $('section.c-wrapper a.card').toArray() : [];
    let maxMain = '';
    let pageHasActive = false;

    for (const el of [...mainCards, ...extraCards]) {
      const item = parseCard($, el);
      if (!item) continue;
      const isMain = mainCards.includes(el);
      if (item.deadline) {
        if (isMain && (!maxMain || item.deadline > maxMain)) maxMain = item.deadline;
        if (item.deadline >= today) {
          if (isMain) pageHasActive = true;
          const prev = items.get(item.uuid) || {};
          items.set(item.uuid, { ...prev, ...item });
        }
      }
    }

    // Les annonces sont triées par date de publication : dès que deux pages
    // consécutives n'ont plus aucune fiche active, les suivantes sont archivées.
    if (page >= 2 && (!maxMain || maxMain < today)) stalePages += 1;
    else stalePages = 0;
    if (stalePages >= 2) break;
  }

  const active = [...items.values()].filter((item) => (
    item.deadline && item.deadline >= today && isAnnouncement(item)
  ));

  for (let i = 0; i < active.length; i += 4) {
    await Promise.all(active.slice(i, i + 4).map((item) => enrich(item)));
    if (i + 4 < active.length) await sleep(250);
  }

  return active
    .filter((item) => item.deadline && item.deadline >= today && isAnnouncement(item))
    .map(buildJob);
}

module.exports = { key: 'emploi-public', label: 'Emploi Public', url: BASE, scrape, enrich };
