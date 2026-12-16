package com.example.data

internal object DefaultNameBank {

    const val MAX_NAME_POOL_SIZE: Int = 2_000

    fun getName(targetGender: String, index: Int, rangeInput: String = ""): Triple<String, String, String> {
        val cappedIndex = index.mod(MAX_NAME_POOL_SIZE)
        if (rangeInput.isNotBlank()) {
            return RegionalNameBank.getNameForRange(rangeInput, targetGender, cappedIndex)
        }
        val isFemale = targetGender.equals("female", ignoreCase = true)
        val firstList = if (isFemale) femaleFirst else maleFirst
        val lastList = if (isFemale) femaleLast else maleLast
        val fName = firstList[cappedIndex.mod(firstList.size)]
        val lName = lastList[(cappedIndex / firstList.size).mod(lastList.size)]
        return Triple(fName, lName, if (isFemale) "female" else "male")
    }

    private val maleFirst = listOf(
        "David", "James", "John", "Robert", "Michael", "William", "Richard", "Joseph", "Thomas", "Charles",
        "Christopher", "Daniel", "Matthew", "Anthony", "Mark", "Donald", "Steven", "Paul", "Andrew", "Joshua"
    )
    private val maleLast = listOf(
        "Smith", "Johnson", "Williams", "Brown", "Jones", "Miller", "Davis", "Garcia", "Rodriguez", "Wilson",
        "Martinez", "Anderson", "Taylor", "Thomas", "Hernandez", "Moore", "Martin", "Jackson", "Thompson", "White"
    )
    private val femaleFirst = listOf(
        "Mary", "Patricia", "Jennifer", "Linda", "Elizabeth", "Barbara", "Susan", "Jessica", "Sarah", "Karen",
        "Lisa", "Nancy", "Betty", "Margaret", "Sandra", "Ashley", "Kimberly", "Emily", "Donna", "Michelle"
    )
    private val femaleLast = listOf(
        "Miller", "Smith", "Johnson", "Williams", "Brown", "Jones", "Davis", "Garcia", "Rodriguez", "Wilson",
        "Martinez", "Anderson", "Taylor", "Thomas", "Hernandez", "Moore", "Martin", "Jackson", "Thompson", "White"
    )
}
