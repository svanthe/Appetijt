/*
 * Appetijt: A local-first meal planning Android application.
 * Copyright (C) 2026 Stefan Van Theemsche
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.svantheemsche.appetijt.domain.matching

import com.svantheemsche.appetijt.domain.model.NormalizedIngredient

/**
 * Heuristically maps a recipe ingredient to a normalized grocery category.
 * The matcher uses this only to narrow fuzzy candidates; unknown ingredients
 * return null and are searched across the full catalog.
 */
internal object IngredientCategoryMapper {

    private val RAW_KEYWORDS: Map<String, List<String>> = linkedMapOf(
        "Groenten en fruit" to listOf(
            "groente", "groenten", "fruit", "appel", "appels", "appelen", "peer", "peren",
            "banaan", "bananen", "sinaasappel", "sinaasappels", "mandarijn", "mandarijnen",
            "clementine", "clementines", "citroen", "citroenen", "limoen", "limoenen",
            "aardappel", "aardappelen", "aardappels", "ui", "uien", "sjalot", "sjalotten",
            "knoflook", "tomaat", "tomaten", "kerstomaat", "kersttomaten", "paprika", "paprikas",
            "wortel", "wortelen", "wortels", "courgette", "courgettes", "komkommer", "komkommers",
            "sla", "salade", "spinazie", "andijvie", "witlof", "rucola", "broccoli", "bloemkool",
            "boerenkool", "spruit", "spruiten", "spruitje", "spruitjes", "champignon", "champignons",
            "prei", "selder", "selderij", "bleekselderij", "bosui", "radijs", "radijsjes", "biet",
            "bieten", "kool", "savooi", "savooiekool", "aubergine", "aubergines", "pompoen",
            "avocado", "avocados", "mango", "kiwi", "druif", "druiven", "aardbei", "aardbeien",
            "framboos", "frambozen", "bosbes", "bosbessen", "braam", "bramen", "kruisbes",
            "kruisbessen", "bes", "bessen", "peterselie", "bieslook", "koriander", "basilicum",
            "munt", "tijm", "rozemarijn", "dille", "salie", "laurier", "erwt", "erwten",
            "doperwt", "doperwten", "sperzieboon", "sperziebonen", "snijboon", "snijbonen",
            "paksoi", "asperge", "asperges", "artisjok", "vijg", "vijgen", "granaatappel",
            "watermeloen", "meloen", "ananas", "perzik", "perziken", "nectarine", "pruim",
            "pruimen", "kers", "kersen", "abrikoos", "abrikozen", "rabarber", "venkel",
            "pastinaak", "knolselder", "schorseneer", "postelein", "veldsla", "waterkers",
            "tauge", "ijsbergsla", "maiskolf"
        ),
        "Droge voeding" to listOf(
            "bloem", "tarwebloem", "volkorenbloem", "meel", "griesmeel", "tarwegriesmeel",
            "rijstmeel", "maizena", "gist", "bakpoeder", "zout", "peper", "kruid", "kruiden",
            "specerij", "specerijen", "suiker", "poedersuiker", "vanillesuiker", "vanille",
            "kaneel", "nootmuskaat", "kruidnagel", "kardemom", "komijn", "kerrie", "curry",
            "paprikapoeder", "oregano", "korianderzaad", "sesam", "maanzaad", "lijnzaad",
            "pompoenzaad", "zonnebloempit", "zonnebloempitten", "rijst", "basmatirijst",
            "pandanrijst", "sushirijst", "risottorijst", "pasta", "spaghetti", "macaroni",
            "penne", "farfalle", "tagliatelle", "lasagne", "noedel", "noedels", "mie", "mihoen",
            "couscous", "bulgur", "quinoa", "polenta", "olie", "olijfolie", "zonnebloemolie",
            "arachideolie", "koolzaadolie", "sesamolie", "azijn", "wijnazijn", "bierazijn",
            "balsamico", "sojasaus", "soja", "vissaus", "oestersaus", "stroop", "amandel",
            "amandelen", "amandelmeel", "walnoot", "walnoten", "hazelnoot", "hazelnoten",
            "cashew", "cashewnoten", "pistache", "pindas", "pinda", "noten", "nootjes",
            "kokos", "kokosrasp", "kokosmeel", "cacao", "cacaopoeder", "paneermeel", "panko",
            "bouillon", "bouillonblokje", "bouillonblokjes", "bouillonpoeder", "linze", "linzen",
            "kikkererwt", "kikkererwten", "spliterwt", "spliterwten", "kapucijner", "bonen",
            "tarwezemelen", "zemelen"
        ),
        "Ontbijt" to listOf(
            "ontbijt", "ontbijtgranen", "cornflakes", "muesli", "granola", "havermout",
            "chocopasta", "pindakaas", "hagelslag", "chocoladevlokken", "chocoladepasta",
            "confituur", "jam", "honing", "koffie", "thee", "espresso", "cappuccino",
            "kruidenthee", "beschuit", "crackers", "cracker", "toast", "brood", "broodje",
            "broodjes", "boterham", "boterhammen", "stokbrood", "ciabatta", "pistolet",
            "pistolets", "matze", "ontbijtkoek", "krentenbol", "krentenbollen", "croissant",
            "croissants", "suikerbrood"
        ),
        "Zuivel" to listOf(
            "melk", "karnemelk", "room", "slagroom", "kookroom", "creme", "fraiche", "yoghurt",
            "kwark", "skyr", "pudding", "vla", "boter", "margarine", "kaas", "mozzarella", "feta",
            "roomkaas", "brie", "camembert", "ei", "eieren", "eiwit", "eigeel", "kefir",
            "amandelmelk", "sojamelk", "havermelk", "kokosmelk", "rijstemelk"
        ),
        "Snoep" to listOf(
            "snoep", "snoepgoed", "chocolade", "chocola", "bonbon", "bonbons", "praline",
            "pralines", "koek", "koeken", "koekje", "koekjes", "cake", "gebak", "taart",
            "patisserie", "snoepje", "snoepjes", "drop", "dropjes", "dropje", "lollie", "lolly",
            "zuurtje", "zuurtjes", "gummibeer", "gummiberen", "vlaai", "wafel", "wafels",
            "stroopwafel", "stroopwafels", "speculaas", "peperkoek", "eierkoek", "muffin",
            "muffins", "brownie", "brownies"
        ),
        "Conserven" to listOf(
            "conserven", "tomatenpuree", "passata", "tomatensaus", "tomatenblokjes", "mosterd",
            "mayonaise", "mayo", "ketchup", "curryketchup", "saus", "barbecuesaus", "soep",
            "olijf", "olijven", "augurk", "augurken", "appelmoes", "pesto", "tapenade",
            "kappertjes", "sambal", "chilisaus", "mais"
        ),
        "Colruyt-beenhouwerij" to listOf(
            "vlees", "gehakt", "rundergehakt", "varkensgehakt", "kip", "kipfilet", "kippenfilet",
            "kippenbout", "kipbout", "kippenborst", "biefstuk", "steak", "varkenslapje",
            "varkenslapjes", "kotelet", "koteletten", "schnitzel", "braadworst", "worst",
            "worsten", "saucijs", "saucijzen", "hamburger", "hamburgers", "gehaktbal",
            "gehaktballen", "balletjes", "kalkoen", "kalkoenfilet", "eend", "eendenborst",
            "lamsvlees", "lamsbout", "kalfsvlees", "varkensfilet", "varkenshaas", "rundvlees",
            "rosbief", "tartaar", "ossobuco", "sukade"
        ),
        "Charcuterie" to listOf(
            "charcuterie", "ham", "hesp", "salami", "prosciutto", "mortadella", "americain",
            "pate", "leverpastei", "cervelaat", "chorizo", "bacon", "spek", "spekjes",
            "pancetta", "coppa", "pepperoni", "boerenham", "achterham", "schouderham",
            "ontbijtspek"
        ),
        "Vis" to listOf(
            "vis", "visfilet", "zalm", "zalmmoot", "zalmfilet", "kabeljauw", "kabeljauwfilet",
            "tonijn", "garnalen", "garnaal", "mosselen", "mossel", "haring", "makreel", "sardine",
            "sardines", "ansjovis", "krab", "kreeft", "calamari", "inktvis", "kibbeling",
            "schelvis", "tong", "schol", "forel", "snoekbaars", "zeebaars", "dorade",
            "zeeduivel", "koolvis", "hei", "heek", "wijting", "pijlstaartrog", "griet", "bot",
            "mul", "harder", "spiering", "lekkerbek", "vissticks"
        ),
        "Dranken" to listOf(
            "drank", "dranken", "water", "bruiswater", "frisdrank", "cola", "fanta", "sprite",
            "limonade", "sap", "appelsap", "sinaasappelsap", "fruitsap", "siroop", "tonic",
            "energiedrank", "sportdrank", "chocomel", "chocolademelk", "bier", "pils", "pilsje",
            "witbier", "lambiek", "geuze", "kriek", "cider"
        ),
        "Wijn" to listOf(
            "wijn", "wijnen", "prosecco", "champagne", "cava", "porto", "sherry", "madeira",
            "moscato", "chardonnay", "merlot", "cabernet", "pinot", "rose", "bordeaux",
            "beaujolais", "riesling", "sauvignon", "tempranillo", "sangria"
        ),
        "Diepvries" to listOf(
            "diepvries", "diepvriesgroenten", "diepvrieserwten", "diepvriespizza", "bevroren",
            "friet", "frietjes", "frites", "pizza", "roomijs", "waterijs", "ijs", "loempia",
            "loempias", "frikandel", "frikandellen", "kroket", "kroketten", "bitterballen",
            "bitterbal"
        ),
        "Borrelhapjes" to listOf(
            "borrelhapje", "borrelhapjes", "chips", "zoutjes", "toastjes", "borrelnootjes",
            "hummus", "kaasblokjes"
        )
    )

    private val KEYWORDS_BY_CATEGORY: Map<String, List<String>> = RAW_KEYWORDS.mapValues { (_, keywords) ->
        keywords.mapNotNull { keyword ->
            IngredientText.fold(keyword).takeIf { it.isNotEmpty() && !it.contains(' ') }
        }.distinct()
    }

    private val QUALIFIER_CATEGORIES: Map<String, String> = mapOf(
        "diepvries" to "Diepvries",
        "bevroren" to "Diepvries"
    )

    private val DRIED_QUALIFIERS: Set<String> = setOf("gedroogd", "gedroogde")
    private val FRESH_QUALIFIERS: Set<String> = setOf("vers", "verse")
    private const val FRESH_PRODUCE_CATEGORY = "Groenten en fruit"
    private const val DRY_GOODS_CATEGORY = "Droge voeding"

    private val PACKAGING_UNIT_CATEGORIES: Map<String, String> = mapOf(
        "blik" to "Conserven"
    )

    private val CANNED_FOOD_SOURCE_CATEGORIES: Set<String> = setOf(
        "Groenten en fruit",
        "Droge voeding",
        "Vis",
        "Colruyt-beenhouwerij",
        "Charcuterie",
        "Conserven"
    )

    private val FRESH_PEPPER_QUALIFIERS: Set<String> = setOf(
        "rood", "rode", "groen", "groene", "geel", "gele", "vers", "verse"
    )

    fun resolve(ingredient: NormalizedIngredient): String? =
        resolveCategories(ingredient)?.singleOrNull()

    fun resolveCategories(ingredient: NormalizedIngredient): Set<String>? {
        val qualifierTokens = ingredient.qualifiers.flatMap { qualifier ->
            IngredientText.tokenize(qualifier, dropStopWords = false)
        }
        val affirmativeQualifierTokens = affirmativeTokens(qualifierTokens)
        for (token in affirmativeQualifierTokens) {
            QUALIFIER_CATEGORIES[token]?.let { return setOf(it) }
        }

        val itemTokens = IngredientText.tokenize(ingredient.item, dropStopWords = false)
        val tokens = (itemTokens + affirmativeQualifierTokens).distinct()
        val keywordCategory = resolveByKeywords(itemTokens, affirmativeQualifierTokens, tokens)
        val hasDried = affirmativeQualifierTokens.any { it in DRIED_QUALIFIERS }
        val hasFresh = affirmativeQualifierTokens.any { it in FRESH_QUALIFIERS }
        val isProduceOrUnknown =
            keywordCategory == null || keywordCategory == FRESH_PRODUCE_CATEGORY
        val effectiveCategories: Set<String>? = when {
            hasDried && hasFresh && isProduceOrUnknown ->
                setOf(FRESH_PRODUCE_CATEGORY, DRY_GOODS_CATEGORY)
            hasDried && !hasFresh && isProduceOrUnknown -> setOf(DRY_GOODS_CATEGORY)
            keywordCategory != null -> setOf(keywordCategory)
            else -> null
        }

        val packagingCategory = ingredient.unit?.trim()?.lowercase()?.let { unit ->
            PACKAGING_UNIT_CATEGORIES[unit]
        }
        return if (
            packagingCategory != null &&
            (
                effectiveCategories == null ||
                    effectiveCategories.all { it in CANNED_FOOD_SOURCE_CATEGORIES }
                )
        ) {
            setOf(packagingCategory)
        } else {
            effectiveCategories
        }
    }

    private fun affirmativeTokens(tokens: List<String>): List<String> =
        tokens.filterIndexed { index, token ->
            token != "niet" && (index == 0 || tokens[index - 1] != "niet")
        }

    private fun resolveByKeywords(
        itemTokens: List<String>,
        qualifierTokens: List<String>,
        tokens: List<String>
    ): String? {
        if (
            itemTokens.any { token -> IngredientText.stem(token) == "peper" } &&
            qualifierTokens.any { token -> token in FRESH_PEPPER_QUALIFIERS }
        ) {
            return "Groenten en fruit"
        }
        if (tokens.isEmpty()) return null

        var bestCategory: String? = null
        var bestScore = 0
        for ((category, keywords) in KEYWORDS_BY_CATEGORY) {
            var score = 0
            for (keyword in keywords) {
                var bestForKeyword = 0
                for (token in tokens) {
                    bestForKeyword = maxOf(bestForKeyword, keywordScore(token, keyword))
                }
                score += bestForKeyword
            }
            if (score > bestScore) {
                bestScore = score
                bestCategory = category
            }
        }
        return bestCategory
    }

    private fun keywordScore(token: String, keyword: String): Int {
        if (token == keyword) return maxOf(token.length, keyword.length) * 2
        val stemToken = IngredientText.stem(token)
        val stemKeyword = IngredientText.stem(keyword)
        return if (stemToken == stemKeyword) {
            maxOf(stemToken.length, stemKeyword.length) * 2
        } else {
            0
        }
    }
}
