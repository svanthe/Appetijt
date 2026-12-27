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

    private val DRIED_QUALIFIERS: Set<String> = setOf("gedroogd", "gedroogde")
    private val FRESH_HERB_QUALIFIERS: Set<String> = setOf("vers", "verse")

    private val DRIED_HERB_WORDS: Set<String> = setOf(
        "basilicum", "peterselie", "bieslook", "koriander", "munt", "tijm",
        "rozemarijn", "dille", "salie", "laurier", "oregano", "dragon",
        "kervel", "marjolein", "majoraan"
    )

    private val HERB_PLANT_PARTS: Set<String> = setOf(
        "blad", "bladeren", "blaadje", "blaadjes",
        "tak", "takk", "takje", "takjes", "takken",
        "twijg", "twijgje", "twijgjes",
        "steel", "stelen", "steeltje", "steeltjes",
        "stengel", "stengels", "stengeltje", "stengeltjes"
    )

    private val HERB_USE_NOTE_PHRASES: List<List<String>> = listOf(
        listOf("naar", "smaak"),
        listOf("naar", "wens"),
        listOf("ter", "garnering"),
        listOf("ter", "versiering"),
        listOf("ter", "decoratie"),
        listOf("indien", "nodig"),
        listOf("om", "te", "garneren"),
        listOf("om", "te", "versieren"),
        listOf("om", "te", "decoreren"),
        listOf("om", "garneren"),
        listOf("om", "versieren"),
        listOf("om", "decoreren")
    )

    private val HERB_USE_NOTE_WORDS: Set<String> = setOf(
        "optioneel", "optionele", "eventueel", "eventuele",
        "garnering", "garnituur", "garneren", "versieren", "decoreren",
        "serveren", "servering", "versiering", "decoratie"
    )

    private val HERB_PREPARATION_NOTE_WORDS: Set<String> = setOf(
        "verkruimeld", "verkruimelde", "gemalen", "fijngemalen",
        "gekneusd", "gekneusde", "verbrijzeld", "verbrijzelde",
        "fijngehakt", "fijngehakte", "fijngesneden", "fijngesneden",
        "grofgehakt", "grofgehakte", "grofgesneden",
        "gebroken", "gehalveerd", "gekwartierd"
    )

    fun resolve(ingredient: NormalizedIngredient): String? =
        resolveCategories(ingredient)?.singleOrNull()

    fun resolveCategories(ingredient: NormalizedIngredient): List<String>? {
        val rawQualifierTokens = ingredient.qualifiers.flatMap { qualifier ->
            IngredientText.tokenize(qualifier, dropStopWords = false)
        }
        val qualifierTokens = allowedAlternativeTokens(rawQualifierTokens)
        for (token in qualifierTokens) {
            QUALIFIER_CATEGORIES[token]?.let { return listOf(it) }
        }

        val itemTokens = IngredientText.tokenize(ingredient.item, dropStopWords = false)
        val qualifierTokenList = qualifierTokens.toList()
        val tokens = (itemTokens + qualifierTokenList).distinct()
        val keywordCategories = resolveByKeywords(itemTokens, qualifierTokenList, tokens)

        val packagingCategory = ingredient.unit?.trim()?.lowercase()?.let { unit ->
            PACKAGING_UNIT_CATEGORIES[unit]
        }
        return if (
            packagingCategory != null &&
            (keywordCategories == null ||
                keywordCategories.all { category -> category in CANNED_FOOD_SOURCE_CATEGORIES })
        ) {
            listOf(packagingCategory)
        } else {
            keywordCategories
        }
    }

    private fun resolveByKeywords(
        itemTokens: List<String>,
        qualifierTokens: List<String>,
        tokens: List<String>
    ): List<String>? {
        if (
            itemTokens.any { token -> IngredientText.stem(token) == "peper" } &&
            qualifierTokens.any { token -> token in FRESH_PEPPER_QUALIFIERS }
        ) {
            return listOf("Groenten en fruit")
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
        val herbItemTokens = removeUseNotePhrases(
            IngredientText.stripMeasurementTokens(itemTokens)
        ).filterNot { token ->
            token in HERB_USE_NOTE_WORDS || token in HERB_PREPARATION_NOTE_WORDS
        }
        val hasHerbToken = herbItemTokens.any { token -> isDriedHerbToken(token) }
        val isHerbOnly = hasHerbToken && herbItemTokens.all { token ->
            isDriedHerbToken(token) || isHerbPlantPart(token)
        }
        val allowedQualifierTokens = allowedAlternativeTokens(qualifierTokens)
        val allowsFresh = allowedQualifierTokens.any { token -> token in FRESH_HERB_QUALIFIERS }
        val allowsDried = allowedQualifierTokens.any { token -> token in DRIED_QUALIFIERS }
        if (isHerbOnly && allowsFresh && allowsDried) {
            return listOf("Groenten en fruit", "Droge voeding")
        }
        val driedHerbOverride = allowsDried && !allowsFresh && isHerbOnly
        if (
            driedHerbOverride &&
            (bestCategory == null || bestCategory == "Groenten en fruit" || bestCategory == "Droge voeding")
        ) {
            return listOf("Droge voeding")
        }
        return bestCategory?.let(::listOf)
    }

    private fun allowedAlternativeTokens(tokens: List<String>): Set<String> {
        val allowed = HashSet<String>()
        var negateNext = false
        for (token in tokens) {
            if (token == "geen" || token == "niet" || token == "zonder") {
                negateNext = true
                continue
            }
            if (!negateNext) allowed += token
            negateNext = false
        }
        return allowed
    }

    private fun removeUseNotePhrases(tokens: List<String>): List<String> {
        var result = tokens
        for (phrase in HERB_USE_NOTE_PHRASES) {
            var index = 0
            while (index + phrase.size <= result.size) {
                if (result.subList(index, index + phrase.size) == phrase) {
                    result = result.subList(0, index) + result.subList(index + phrase.size, result.size)
                } else {
                    index++
                }
            }
        }
        val withoutExclusions = ArrayList<String>(result.size)
        var index = 0
        while (index < result.size) {
            if (result[index] == "zonder" &&
                index + 1 < result.size &&
                isHerbPlantPart(result[index + 1])
            ) {
                index += 2
            } else {
                withoutExclusions += result[index]
                index++
            }
        }
        return withoutExclusions
    }

    private fun isDriedHerbToken(token: String): Boolean =
        token in DRIED_HERB_WORDS || IngredientText.stem(token) in DRIED_HERB_WORDS

    private fun isHerbPlantPart(token: String): Boolean =
        token in HERB_PLANT_PARTS || IngredientText.stem(token) in HERB_PLANT_PARTS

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
