package experiment

// Written by extract.py: one operation per line.
internal val qualtrics: String = """
POST directories/{DirectoryId:string}/mailinglists/{MailingListId:string}/contacts
GET distributions
POST distributions
GET distributions/{DistributionId:string}/links
DELETE eventsubscriptions
POST eventsubscriptions
GET eventsubscriptions/{SubscriptionId:string}
GET survey-definitions/{SurveyId:string}
"""
